//
//  ServicesListAbout.swift
//  Clearlist
//
//  "Learn What My Lists Are For" (ClearList V2 A12, "Reading the lists themselves"; android/docs/API_CONTRACT.md §17.9): an
//  optional setting, off until the person turns it on. The name of each of their lists and up to 12 of its item names go to the
//  server once, a few general words come back, and they are kept on this device with what filing has learned
//  (`FilingMemory.about`). While it is off nothing is sent. Nothing waits for it, and nothing is asked twice by itself.
//  Android: `core/data` `ListAboutReader`.
//

import Foundation
import Observation
import SwiftData

/// A list as it is sent. `own`: nil for a shared one, which the server reads itself.
nonisolated struct ListToRead: Equatable, Sendable {
    struct Own: Equatable, Sendable {
        var kind: String
        var items: [String]
    }

    var id: String
    var name: String
    var own: Own?

    static let maxItems = 12, maxLength = 120

    /// At most `maxLength` UTF-16 units, as the server counts them, never in the middle of a character.
    static func cut(_ text: String) -> String {
        guard text.utf16.count > maxLength else { return text }
        var out = "", count = 0
        for character in text {
            count += character.utf16.count
            if count > maxLength { break }
            out.append(character)
        }
        return out
    }

    var json: [String: Any] {
        ["id": id, "own": own.map { ["name": Self.cut(name), "kind": $0.kind, "items": $0.items.map(Self.cut)] as [String: Any] } ?? NSNull()]
    }
}

extension AskClient {
    /// What the server said of one list. `words` nil: it wasn't read. `isMissing`: the server has no such list.
    struct ListAnswer: Equatable {
        var words: [String]?
        var isMissing = false
    }

    func listsStatus() async throws -> AskStatus { try Self.status(try await call(["op": "lists_status"])) }

    /// `version`: the notice's, or nil to withdraw.
    func listsConsent(version: Int?) async throws -> AskStatus {
        try Self.status(try await call(["op": "lists_consent", "version": version.map { $0 as Any } ?? NSNull()]))
    }

    /// One request, never repeated here: `unit` is new each time.
    func lists(_ lists: [ListToRead], locale: String) async throws -> [String: ListAnswer] {
        let json = try await call(["op": "lists", "unit": UUID().uuidString.lowercased(), "locale": locale, "lists": lists.map(\.json)],
                                  timeout: Self.askTimeout)
        guard let rows = json["lists"]?.array else { throw AskFailure.unreachable }
        return Dictionary(rows.compactMap { row -> (String, ListAnswer)? in
            guard let id = row["id"]?.string else { return nil }
            return (id, ListAnswer(words: row["words"]?.array?.compactMap(\.string), isMissing: row["skipped"]?.string == "not_found"))
        }, uniquingKeysWith: { first, _ in first })
    }
}

@MainActor @Observable
final class ListAboutReader {
    static let shared = ListAboutReader()

    /// The version of the notice in `ListAboutText`. The server refuses an agreement to another one.
    static let noticeVersion = 1
    static let batch = 10

    private(set) var isOn = false
    private(set) var isReading = false
    /// The setting is being turned on or off.
    private(set) var isChanging = false
    /// What `lists_status` last said; nil until it is known.
    private(set) var isAvailable: Bool?
    /// Why the last round ended early: offline, limit, paused, unavailable or failed.
    private(set) var stopped: String?
    /// Something the person should know about the switch itself.
    private(set) var message: String?
    /// How many lists have words, and how many are still to be read.
    private(set) var counts = (read: 0, waiting: 0)

    @ObservationIgnored private let client: AskClient
    @ObservationIgnored private let places: @MainActor () -> InboxPlaces
    @ObservationIgnored private let store: @MainActor () -> FilingMemoryStore
    @ObservationIgnored private let isAllowed: @MainActor () -> Bool
    @ObservationIgnored private let today: () -> Int
    @ObservationIgnored private let locale: Locale
    /// Moves when the setting is turned off, so an answer still on its way is dropped.
    @ObservationIgnored private var round = 0

    init(client: AskClient = AskClient(transport: SupabaseAskTransport(supabase: .shared)),
         places: @escaping @MainActor () -> InboxPlaces = { InboxStore.shared.places() },
         store: @escaping @MainActor () -> FilingMemoryStore = { InboxStore.shared.filingMemory },
         isAllowed: @escaping @MainActor () -> Bool = { V2Flags.shell() && InboxStore.shared.universal && InboxSmartFiling.isEnabled },
         today: @escaping () -> Int = { InboxLearningStore.today() }, locale: Locale = .current) {
        self.client = client
        self.places = places
        self.store = store
        self.isAllowed = isAllowed
        self.today = today
        self.locale = locale
    }

    /// The lists still to be read. Never one kept only on this device or "Kept for later", an archived or viewed one, a
    /// template, a group or a stop of a trip; nor an empty one whose purpose the person wrote.
    static func toRead(_ places: InboxPlaces, about: ListsAbout, today: Int) -> [ListToRead] {
        let kept = InboxKeptList.id(for: places.scope).uuidString.lowercased()
        let ids = Set(DestinationSuggest.eligible(places.containers).filter { $0.kind != "group" && $0.id != kept }.map(\.id))
        var seen: Set<UUID> = []   // iCloud can hold a list twice
        return places.lists.compactMap { list in
            let id = list.id.uuidString.lowercased()
            guard ids.contains(id), seen.insert(list.id).inserted, about.wants(id, named: list.name, today: today) else { return nil }
            if list.isSharedRemotely { return ListToRead(id: id, name: list.name) }
            guard list.isEligibleForBackup(in: places.scope) else { return nil }
            let items = list.items.filter { !$0.isDeleted }.sorted { $0.createdAt > $1.createdAt }.prefix(ListToRead.maxItems).map(\.name)
            if items.isEmpty, !(list.purpose ?? "").isEmpty { return nil }
            return ListToRead(id: id, name: list.name, own: .init(kind: list.listType.rawValue, items: items))
        }
    }

    /// For Settings: what is on this device, then what the server says.
    func load() async {
        message = nil
        refresh()
        guard isAllowed() || isOn, store().scope != "guest" else { return }
        do {
            let status = try await client.listsStatus()
            isAvailable = status.available
            if stopped == "offline" { stopped = nil }
            if isOn, !status.consent { endedElsewhere(store()) }
        } catch let failure as AskFailure where failure == .unreachable {
            stopped = "offline"
        } catch is CancellationError {
        } catch { isAvailable = false }
    }

    /// After the notice: records the agreement, then the setting is on.
    func turnOn() async {
        let store = store()
        guard !isChanging, store.scope != "guest" else { return }
        isChanging = true
        message = nil
        defer { isChanging = false; refresh() }
        do {
            let status = try await client.listsConsent(version: Self.noticeVersion)
            guard status.available, status.consent else { throw AskFailure.unavailable }
            guard self.store().scope == store.scope else { return }
            store.change { $0.about = ListsAbout(); $0.withdrawsAbout = nil }
        } catch { message = ListAboutText.notTurnedOn(error as? AskFailure ?? .unreachable) }
    }

    /// Every word goes at once; then the server hears that the agreement is withdrawn, now or when it can be reached.
    func turnOff() async {
        let store = store()
        guard store.memory.about != nil else { return }
        round += 1
        message = nil
        store.change { $0.about = nil; $0.withdrawsAbout = true }
        refresh()
        await withdraw(store)
    }

    private func withdraw(_ store: FilingMemoryStore) async {
        guard !isChanging else { return }
        isChanging = true
        defer { isChanging = false }
        guard let status = try? await client.listsConsent(version: nil), !status.consent, store.memory.withdrawsAbout == true else { return }
        store.change { $0.withdrawsAbout = nil }
    }

    /// Reads what is still to be read, `batch` lists at a time. The first refusal ends the round, and nothing more is asked by
    /// itself that day (`byHand`: the person's own tap may).
    func run(byHand: Bool = false) async {
        let store = store()
        refresh()
        guard store.scope != "guest", !isReading else { return }
        if store.memory.withdrawsAbout == true { await withdraw(store) }
        guard let about = store.memory.about, isAllowed(), byHand || about.stopped?.day != today() else { return }
        let pending = Self.toRead(places(), about: about, today: byHand ? .min : today())
        guard !pending.isEmpty else {
            if about.stopped != nil { store.change { $0.about?.stopped = nil }; refresh() }
            return
        }
        let round = round
        isReading = true
        stopped = nil
        defer { isReading = false; refresh() }
        for start in stride(from: 0, to: pending.count, by: Self.batch) {
            let lists = Array(pending[start..<min(start + Self.batch, pending.count)])
            do {
                let answers = try await client.lists(lists, locale: tag)
                // Signed out, another account, or turned off meanwhile: the answer isn't kept.
                guard isCurrent(store, round) else { return }
                keep(answers, of: lists, in: store)
            } catch is CancellationError {
                return
            } catch {
                guard isCurrent(store, round) else { return }
                return stop(error as? AskFailure ?? .unreachable, lists, store)
            }
        }
    }

    private func isCurrent(_ store: FilingMemoryStore, _ round: Int) -> Bool {
        self.round == round && self.store().scope == store.scope && store.memory.about != nil
    }

    private func keep(_ answers: [String: AskClient.ListAnswer], of lists: [ListToRead], in store: FilingMemoryStore) {
        let today = today()
        store.change { memory in
            for list in lists {
                let answer = answers[list.id]
                memory.about?.record(list.id, named: list.name, words: answer?.words, missing: answer?.isMissing ?? true, today: today)
            }
            memory.about?.stopped = nil
        }
    }

    private func stop(_ failure: AskFailure, _ lists: [ListToRead], _ store: FilingMemoryStore) {
        let reason: String
        switch failure {
        case .consentRequired: return endedElsewhere(store)
        // Nothing was asked: it may try when the app is next opened.
        case .unreachable: stopped = "offline"; return
        case .limitReached: reason = "limit"
        case .paused, .rateLimited: reason = "paused"
        case .unavailable: reason = "unavailable"
        case .signedOut, .accountUnavailable, .inProgress: reason = "failed"
        default:
            // These lists may be the reason, so it counts as one of their readings.
            keep([:], of: lists, in: store)
            reason = "failed"
        }
        let today = today()
        store.change { $0.about?.stopped = .init(reason: reason, day: today) }
    }

    /// The person withdrew it on another device, or the notice has changed: it is off here too.
    private func endedElsewhere(_ store: FilingMemoryStore) {
        round += 1
        store.change { $0.about = nil }
        refresh()
        message = ListAboutText.endedElsewhere
    }

    private func refresh() {
        let store = store(), about = store.memory.about
        isOn = about != nil
        if let about {
            if stopped != "offline" { stopped = about.stopped?.reason }
            counts = (about.lists.values.filter { !$0.words.isEmpty }.count, Self.toRead(places(), about: about, today: .min).count)
        } else {
            stopped = nil
            counts = (0, 0)
        }
    }

    /// Language and region, as the server takes them.
    private var tag: String {
        let language = locale.language.languageCode?.identifier ?? "en"
        return locale.region.map { "\(language)-\($0.identifier)" } ?? language
    }
}

/// The setting's words. OWNER REVIEW: all of them. Keep the notice in step with web/src/pages/Legal.tsx and Android's
/// strings_list_about.xml; a changed notice needs a new `ListAboutReader.noticeVersion` and the server's `consent_version`.
nonisolated enum ListAboutText {
    static let title = "Learn What My Lists Are For"
    static let noticeTitle = "Let ClearList Read Your Lists?"
    static let notice = "ClearList sends the name of each of your lists and up to 12 of its item names to Anthropic, our AI provider, to learn what the list is for. It does this once for each list, and again if you rename it. For a shared list, that is its name and items you added. What they say may be shared with Anthropic, including any health or other sensitive details. By continuing, you consent to this. You can turn it off here at any time, and what was learned is then removed."
    static let off = "Off by default. It helps ClearList suggest the right list for what you save."
    static let endedElsewhere = "This was turned off, because your agreement is no longer in place. What was learned was removed."

    static func notTurnedOn(_ failure: AskFailure) -> String {
        switch failure {
        case .unreachable: return "ClearList couldn't be reached, so this stays off. Check your connection and try again."
        case .rejected: return "Update ClearList to turn this on."
        case .unavailable: return "This isn't available on your account yet."
        default: return "ClearList couldn't turn this on. Try again."
        }
    }

    static func state(isOn: Bool, isReading: Bool, stopped: String?, read: Int, waiting: Int) -> String {
        guard isOn else { return stopped == "offline" ? "ClearList can't be reached. Check your connection." : off }
        if isReading { return "Reading your lists… You can carry on using ClearList." }
        switch stopped {
        case "offline": return "You're offline. ClearList reads the rest when you're back."
        case "limit": return "This month's readings are used up. The rest are read later."
        case "paused": return "AI reading is paused. ClearList tries again another day."
        case "unavailable": return "This isn't available just now. What was learned still helps."
        case "failed": return "Some lists couldn't be read. ClearList tries again another day."
        default: break
        }
        let done = read == 0 ? "Nothing learned yet." : read == 1 ? "Learned what 1 list is for." : "Learned what \(read) lists are for."
        return waiting == 0 ? done : done + " More to read: \(waiting)."
    }
}
