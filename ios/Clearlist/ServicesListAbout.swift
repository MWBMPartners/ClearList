//
//  ServicesListAbout.swift
//  Clearlist
//
//  Lists the AI may see (ClearList V2 A13, docs/clearlist-v2/AI_LISTS.md; android/docs/API_CONTRACT.md §20), and a few general
//  words for what each list is for, kept on this device with what filing has learned (`FilingMemory.about`).
//
//  Two settings. Where the phone has Apple's on-device model (ServicesListDescriber.swift), the phone reads the lists: on by
//  default, and nothing is sent. The switch is separate and off until the person agrees to the notice: it lets the server keep a
//  menu of the lists that aren't private, and, where the phone has no model, reads each of those once. A private list goes in
//  neither, and the phone's model doesn't read one either. The locks are the account's, and Ask honours them with the switch
//  off too. Android: `core/data` `ListAboutReader`.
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

    static let maxItems = 12

    var json: [String: Any] {
        ["id": id, "own": own.map { ["name": MenuList.cut(name), "kind": $0.kind, "items": $0.items.map(MenuList.cut)] as [String: Any] } ?? NSNull()]
    }
}

extension AskClient {
    /// What the server said of one list. `words` nil: it wasn't read. `isMissing`: the server has no such list.
    struct ListAnswer: Equatable {
        var words: [String]?
        var isMissing = false
    }

    struct ListsStatus: Equatable {
        var status: AskStatus
        /// The version of the agreement that is live, if any. The switch is on at `noticeVersion` or more.
        var agreed: Int?
        /// The server reads captures with a menu of lists.
        var menu: Bool
        /// The locks it has, "private" or "open" by list id. Nil: it didn't say.
        var locks: [String: String]?
    }

    private static func locks(_ json: InboxJSON) -> [String: String]? {
        json["private"]?.array.map { rows in
            Dictionary(rows.compactMap { row -> (String, String)? in
                guard let id = row["id"]?.string, let state = row["state"]?.string else { return nil }
                return (id.lowercased(), state)
            }, uniquingKeysWith: { first, _ in first })
        }
    }

    private static func listsStatus(_ json: InboxJSON) throws -> ListsStatus {
        var menu = false
        if case .bool(let value)? = json["menu"] { menu = value }
        return ListsStatus(status: try status(json), agreed: json["agreed"]?.int, menu: menu, locks: locks(json))
    }

    func listsStatus() async throws -> ListsStatus { try Self.listsStatus(try await call(["op": "lists_status"])) }

    /// `version`: the notice's, or nil to withdraw.
    func listsConsent(version: Int?) async throws -> ListsStatus {
        try Self.listsStatus(try await call(["op": "lists_consent", "version": version.map { $0 as Any } ?? NSNull()]))
    }

    /// The whole set of locks, after these changes.
    func listsPrivate(_ changes: [String: String]) async throws -> [String: String] {
        let set = changes.sorted { $0.key < $1.key }.map { ["id": $0.key, "state": $0.value] }
        guard let locks = Self.locks(try await call(["op": "lists_private", "set": set])) else { throw AskFailure.unreachable }
        return locks
    }

    /// An empty list clears the menu. Returns why each list that was left out was, by id.
    func listsMenu(_ lists: [MenuList]) async throws -> [String: String] {
        let json = try await call(["op": "lists_menu", "lists": lists.map(\.json)])
        return Dictionary((json["left_out"]?.array ?? []).compactMap { row -> (String, String)? in
            guard let id = row["id"]?.string, let why = row["why"]?.string else { return nil }
            return (id.lowercased(), why)
        }, uniquingKeysWith: { first, _ in first })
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
    static let noticeVersion = 2
    static let batch = 10

    /// The switch: the AI may see the lists that aren't private.
    private(set) var isOn = false
    /// The phone's own reading, where it can do it.
    private(set) var isPhoneOn = false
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
    /// The phone's own model does it, or will once it is ready.
    private(set) var onPhone = false
    private(set) var phone = PhoneModelState.unsupported
    /// While the switch is on: every list and its lock, by name.
    private(set) var lists: [ListAccess] = []
    /// A change to what the server holds hasn't reached it.
    private(set) var isUnsaved = false
    /// The one suggestion to turn it on is waiting to be shown.
    private(set) var isOfferDue = false
    /// Agreed, and Private Lists not yet closed with Done: nothing has been sent.
    private(set) var needsReview = false
    /// The review has opened by itself since Settings was last shown.
    @ObservationIgnored var reviewShown = false

    @ObservationIgnored private let describer: any ListDescribing
    @ObservationIgnored private let client: AskClient
    @ObservationIgnored private let places: @MainActor () -> InboxPlaces
    @ObservationIgnored private let store: @MainActor () -> FilingMemoryStore
    @ObservationIgnored private let isAllowed: @MainActor () -> Bool
    @ObservationIgnored private let today: () -> Int
    @ObservationIgnored private let locale: Locale
    /// Moves when the setting is turned off, so an answer still on its way is dropped.
    @ObservationIgnored private var round = 0
    @ObservationIgnored private var isSyncing = false
    @ObservationIgnored private var syncsAgain = false

    init(client: AskClient = AskClient(transport: SupabaseAskTransport(supabase: .shared)),
         places: @escaping @MainActor () -> InboxPlaces = { InboxStore.shared.places() },
         store: @escaping @MainActor () -> FilingMemoryStore = { InboxStore.shared.filingMemory },
         isAllowed: @escaping @MainActor () -> Bool = { V2Flags.shell() && InboxStore.shared.universal && InboxSmartFiling.isEnabled },
         today: @escaping () -> Int = { InboxLearningStore.today() }, locale: Locale = .current,
         describer: any ListDescribing = PhoneListDescriber()) {
        self.describer = describer
        self.client = client
        self.places = places
        self.store = store
        self.isAllowed = isAllowed
        self.today = today
        self.locale = locale
    }

    /// The lists that can be read at all, by id. Never "Kept for later", an archived or viewed one, a template, a group or a stop of a
    /// trip.
    private static func readable(_ places: InboxPlaces) -> [(id: String, list: ClearList)] {
        let kept = InboxKeptList.id(for: places.scope).uuidString.lowercased()
        let ids = Set(DestinationSuggest.eligible(places.containers).filter { $0.kind != "group" && $0.id != kept }.map(\.id))
        var seen: Set<UUID> = []   // iCloud can hold a list twice
        return places.lists.compactMap { list in
            let id = list.id.uuidString.lowercased()
            return ids.contains(id) && seen.insert(list.id).inserted ? (id, list) : nil
        }
    }

    /// What there is to say of a list: everything on it. A ticked item says as much about what the list is for as one still to do.
    private static func written(_ list: ClearList) -> [ListItem] { list.items.filter { !$0.isDeleted } }

    /// The lists the phone's model is still to look at: with three things on it or more, not private, and none the inbox's sensitive
    /// check holds. With the switch off, one kept only on this device too, since nothing leaves it.
    static func toDescribe(_ places: InboxPlaces, memory: FilingMemory) -> [(id: String, name: String, list: ListToDescribe, stage: Int)] {
        let about = memory.about ?? ListsAbout()
        return readable(places).compactMap { id, list in
            let items = written(list), stage = ListToDescribe.stage(items.count)
            guard about.wantsDescribing(id, named: list.name, stage: stage),
                  !isLeftOut(list, id: id, scope: places.scope, memory: memory) else { return nil }
            let read = ListToDescribe(name: list.name, kind: list.listType.rawValue, items: items.sorted { $0.createdAt > $1.createdAt }.map(\.name))
            return ListToDescribe.stage(read.items.count) > 0 && !read.isHeld ? (id, list.name, read, stage) : nil
        }
    }

    /// The lists still to be read by the server: not private, with three things on them or more.
    static func toRead(_ places: InboxPlaces, about: ListsAbout, memory: FilingMemory, today: Int) -> [ListToRead] {
        readable(places).compactMap { id, list in
            guard written(list).count >= 3, about.wants(id, named: list.name, today: today),
                  !lock(list, id: id, scope: places.scope, memory: memory).isLeftOut else { return nil }
            if list.isSharedRemotely { return ListToRead(id: id, name: list.name) }
            let items = written(list).sorted { $0.createdAt > $1.createdAt }.prefix(ListToRead.maxItems).map(\.name)
            return ListToRead(id: id, name: list.name, own: .init(kind: list.listType.rawValue, items: items))
        }
    }

    /// What filing has taught of a list: what the things chosen for it were to be kept under.
    private static func learnedWords(_ list: ClearList, _ memory: FilingMemory) -> [String] {
        written(list).flatMap { item in
            [item.id, item.sameItemID].compactMap { $0?.uuidString.lowercased() }.flatMap { memory.belongs?[$0] ?? [] }
        }.sorted()
    }

    /// By its name, read with its words, as the server reads it; and by the captures' own check over what is on it.
    private static func looksSensitive(_ list: ClearList, id: String, memory: FilingMemory) -> Bool {
        let words = [list.purpose ?? ""] + (memory.about?.words(for: id, named: list.name) ?? []) + learnedWords(list, memory)
        return ListMatter.isHeld(list.name, words: words.filter { !$0.isEmpty })
            || SensitiveWords.isHeld(([list.name, list.purpose ?? ""] + written(list).map(\.name)).joined(separator: "\n"))
    }

    static func lock(_ list: ClearList, id: String, scope: String, memory: FilingMemory) -> ListLock {
        let access = memory.ai ?? AIListState(), why = automatic(list, id: id, memory: memory)
        return ListLock.of(onlyHere: !list.isSharedRemotely && !list.isEligibleForBackup(in: scope), shared: why == .shared,
                           sensitive: why == .sensitive, saved: access.saved[id], pending: access.pending[id],
                           renamed: access.isRenamed(id, name: list.name))
    }

    /// Whether nothing of this list goes to an AI, the phone's own model included: with the switch on, by its lock; with it off,
    /// only by a lock the person set.
    static func isLeftOut(_ list: ClearList, id: String, scope: String, memory: FilingMemory) -> Bool {
        guard let access = memory.ai else { return false }
        return access.isOn ? lock(list, id: id, scope: scope, memory: memory).isLeftOut
            : access.saved[id] == "private" || access.pending[id] == "private"
    }

    /// Why a list is private by itself: by this phone's look, or because the server left it out of the menu.
    static func automatic(_ list: ClearList, id: String, memory: FilingMemory) -> ListLockReason? {
        let held = memory.ai?.heldBack?[id]
        return list.isSharedRemotely || held == "shared" ? .shared
            : held == "sensitive" || memory.about?.isHeld(id, named: list.name) == true || looksSensitive(list, id: id, memory: memory)
                ? .sensitive : nil
    }

    /// The menu: what the server is to hold of each list that isn't private.
    static func menu(_ places: InboxPlaces, memory: FilingMemory) -> [MenuList] {
        let open = readable(places).filter { !lock($0.list, id: $0.id, scope: places.scope, memory: memory).isLeftOut }
            .sorted { $0.list.updatedAt > $1.list.updatedAt }.prefix(MenuList.maxLists)
        return open.map { id, list in
            let items = written(list).sorted { $0.createdAt > $1.createdAt }.map { item in
                let belongs = [item.id, item.sameItemID].compactMap { $0?.uuidString.lowercased() }.first { memory.belongs?[$0] != nil }.flatMap { memory.belongs?[$0] }
                return PurposeItem(title: item.name, chosen: belongs != nil, belongs: belongs)
            }
            return MenuList(id: id, name: list.name, kind: MenuList.kinds.contains(list.listType.rawValue) ? list.listType.rawValue : "general",
                            words: ListMenu.words(name: list.name, purpose: list.purpose, about: memory.about?.words(for: id, named: list.name) ?? [],
                                                  items: items, language: Locale.current.language.languageCode?.identifier ?? "en"),
                            shared: list.isSharedRemotely)
        }
    }

    /// For Settings: what is on this device, then what the server says.
    func load() async {
        message = nil
        reviewShown = false
        let store = store()
        takeOver(store)
        dropOldAgreement(store)
        refresh()
        guard isAllowed() || isOn, store.scope != "guest" else { return }
        if store.memory.withdrawsAbout == true { await withdraw(store) }
        do {
            let reply = try await client.listsStatus()
            guard self.store().scope == store.scope else { return }
            isAvailable = reply.status.available && reply.status.consentVersion == Self.noticeVersion
            if stopped == "offline" { stopped = nil }
            keepLocks(reply.locks, in: store)
            if isOn {
                if (reply.agreed ?? 0) < Self.noticeVersion { endedElsewhere(store) }
                else { store.change { $0.ai?.hasMenu = reply.menu } }
            }
        } catch let failure as AskFailure where failure == .unreachable {
            stopped = "offline"
        } catch is CancellationError {
        } catch { isAvailable = false }
        refresh()
    }

    /// The account's locks, for Ask: read with the other calls it makes, and kept with the switch off too.
    func readLocks(with client: AskClient) async {
        let store = store()
        guard store.scope != "guest", let reply = try? await client.listsStatus(), self.store().scope == store.scope else { return }
        keepLocks(reply.locks, in: store)
        refresh()
    }

    private func keepLocks(_ locks: [String: String]?, in store: FilingMemoryStore) {
        store.change {
            var access = $0.ai ?? AIListState()
            access.locksRead = true
            if let locks { access.saved = locks }
            $0.ai = access
        }
    }

    /// Whether this phone knows which lists the account keeps private. A guest has no account to keep any.
    var locksKnown: Bool {
        let store = store()
        guard store.scope != "guest" else { return true }
        guard let access = store.memory.ai else { return false }
        return access.isOn || access.locksRead == true || !access.saved.isEmpty
    }

    /// Words a reading made under the earlier agreement, which the switch replaces.
    private func dropOldAgreement(_ store: FilingMemoryStore) {
        guard store.memory.ai?.isOn != true, let about = store.memory.about, about.onPhone != true else { return }
        store.change { $0.endAbout(); $0.withdrawsAbout = true }
        message = ListAboutText.replaced
    }

    /// The app came to the front.
    func comeForward() async {
        let store = store()
        // The server is asked only where the switch has been met with, or words from its reading are still here.
        let memory = store.memory
        guard memory.ai?.offer != nil || memory.about.map({ $0.onPhone != true }) == true || memory.withdrawsAbout == true else { return await run() }
        await load()
        await run()
    }

    /// After the notice: records the agreement, then the switch is on.
    func turnOn() async {
        let store = store()
        guard !isChanging, store.scope != "guest" else { return }
        isChanging = true
        message = nil
        defer { isChanging = false; refresh() }
        // Which notice they saw.
        refresh()
        do {
            let reply = try await client.listsConsent(version: Self.noticeVersion)
            guard reply.status.available, (reply.agreed ?? 0) >= Self.noticeVersion else { throw AskFailure.unavailable }
            guard self.store().scope == store.scope else { return }
            let phoneReads = onPhone
            reviewShown = false
            store.change {
                var access = $0.ai ?? AIListState()
                (access.isOn, access.sent, access.offer, access.hasMenu) = (true, nil, "done", reply.menu)
                (access.needsReview, access.toldItems, access.locksRead) = (true, !phoneReads, true)
                if let locks = reply.locks { access.saved = locks }
                $0.ai = access
                $0.withdrawsAbout = nil
                if !phoneReads { $0.startAbout(onPhone: false) }
            }
        } catch { message = ListAboutText.notTurnedOn(error as? AskFailure ?? .unreachable) }
    }

    /// Done on Private Lists: now the menu goes, and what is to be read is read.
    func finishReview() async {
        let store = store()
        guard store.memory.ai?.needsReview == true else { return }
        store.change { $0.ai?.needsReview = nil }
        refresh()
        await run()
    }

    /// What the server's reading learned goes at once; then the server hears that the agreement is withdrawn, which removes its
    /// menu, now or when it can be reached. What the phone itself learned stays: that is the other setting.
    func turnOff() async {
        let store = store()
        guard store.memory.ai?.isOn == true else { return }
        round += 1
        message = nil
        stopped = nil
        store.change {
            $0.ai?.isOn = false
            $0.ai?.sent = nil
            $0.ai?.needsReview = nil
            if $0.about?.onPhone != true { $0.endAbout() }
            $0.withdrawsAbout = true
        }
        refresh()
        await withdraw(store)
    }

    /// "Delete Smart Inbox Data": the switch goes off, and every local copy goes.
    func forget() async {
        let store = store()
        if store.memory.about?.onPhone == true || onPhone && isAllowed() { setOnPhone(false) }
        await turnOff()
        if store.memory.ai != nil { store.change { $0.ai = nil } }
        refresh()
    }

    /// The person's setting for the phone's own reading. Off, every word goes at once.
    func setOnPhone(_ on: Bool) {
        let store = store()
        guard store.scope != "guest" else { return }
        round += 1
        store.change {
            if on { $0.startAbout(onPhone: true) } else { $0.endAbout(); $0.offOnPhone = true }
        }
        refresh()
    }

    /// The phone can do now what Haiku did: no list is sent to be read again, and the words there are stay.
    private func takeOver(_ store: FilingMemoryStore) {
        let phone = describer.state(locale)
        // It can't any more, and the switch is on: the server reads what hasn't been read.
        if phone != .ready, phone != .preparing, store.memory.ai?.isOn == true,
           store.memory.about == nil || store.memory.about?.onPhone == true {
            store.change { $0.startAbout(onPhone: false) }
        }
        guard phone == .ready, let about = store.memory.about, about.onPhone != true else { return }
        round += 1
        let stages = Dictionary(Self.readable(places()).map { ($0.id, ListToDescribe.stage(Self.written($0.list).count)) }, uniquingKeysWith: max)
        store.change { $0.startAbout(onPhone: true, stage: { stages[$0] ?? 0 }) }
    }

    // MARK: Private lists

    /// An unlocked shared list whose name is no longer the one it was unlocked under goes back to automatic, and the server is
    /// told as of any other change. One unlocked on another device is taken under the name it has when first seen here.
    private func checkNames(_ store: FilingMemoryStore) {
        guard let access = store.memory.ai, access.isOn, store.scope != "guest" else { return }
        var next = access
        for (id, list) in Self.readable(places()) where (access.pending[id] ?? access.saved[id]) == "open" {
            if list.isSharedRemotely, access.isRenamed(id, name: list.name) {
                next.renamed = (next.renamed ?? []).union([id])
                next.openedAs?[id] = nil
                next.pending[id] = "auto"
            } else if access.openedAs?[id] == nil, access.renamed?.contains(id) != true {
                next.openedAs = (next.openedAs ?? [:]).merging([id: list.name]) { _, new in new }
            }
        }
        if next != access { store.change { $0.ai = next } }
    }

    /// The person renamed a list on this phone: it stays unlocked under its new name.
    func renamed(_ list: ClearList, from old: String) {
        let store = store(), id = list.id.uuidString.lowercased()
        guard store.memory.ai?.openedAs?[id] == old else { return }
        let name = list.name
        store.change { $0.ai?.openedAs?[id] = name }
    }

    /// Whether nothing of this list goes by itself (`isLeftOut`).
    func isPrivate(_ list: ClearList) -> Bool {
        let store = store()
        return Self.isLeftOut(list, id: list.id.uuidString.lowercased(), scope: store.scope, memory: store.memory)
    }

    /// A list that is private now keeps none of the words the phone's model wrote for it. What the person typed is on the list.
    private func forgetPrivate(_ store: FilingMemoryStore) {
        let memory = store.memory
        guard memory.ai != nil, let about = memory.about, about.onPhone == true else { return }
        let places = places()
        var next = about
        for (id, list) in Self.readable(places)
        where next.lists[id] != nil && Self.isLeftOut(list, id: id, scope: places.scope, memory: memory) {
            next.forget(id, named: list.name, held: Self.automatic(list, id: id, memory: memory) == .sensitive)
        }
        if next != about { store.change { $0.about = next } }
    }

    /// Which list a reading said its subject fits, as filing may use it (API_CONTRACT §20.6): nil with the switch off, and only of lists that
    /// are still here, can be added to and aren't private now.
    func choice(_ said: InboxJSON?, _ places: InboxPlaces) -> ReadingChoice? {
        guard let said, let fit = said["fit"]?.string, let access = store().memory.ai, access.isOn else { return nil }
        let open = Self.readable(places).filter { !Self.lock($0.list, id: $0.id, scope: places.scope, memory: store().memory).isLeftOut }.map(\.id)
        return ReadingChoice(list: said["list"]?.string?.lowercased(), also: said["also"]?.array?.compactMap { $0.string?.lowercased() }, fit: fit, menu: open)
    }

    /// The person's tap on a list's lock. It shows as on once the server has it.
    func setPrivate(_ locked: Bool, id: String) async {
        let store = store()
        guard store.memory.ai?.isOn == true, let list = Self.readable(places()).first(where: { $0.id == id })?.list,
              list.isSharedRemotely || list.isEligibleForBackup(in: store.scope) else { return }
        let why = Self.automatic(list, id: id, memory: store.memory)
        let state = ListLock.state(locked: locked, shared: why == .shared, sensitive: why == .sensitive)
        let name = list.name
        store.change {
            $0.ai?.pending[id] = state
            $0.ai?.renamed?.remove(id)
            var openedAs = $0.ai?.openedAs ?? [:]
            openedAs[id] = state == "open" ? name : nil
            $0.ai?.openedAs = openedAs
        }
        refresh()
        await sync()
    }

    /// Sends the locks still to be saved, then the menu if it has changed.
    func sync() async {
        guard !isSyncing else { syncsAgain = true; return }
        isSyncing = true
        defer { isSyncing = false; refresh() }
        repeat {
            syncsAgain = false
            let store = store()
            checkNames(store)
            guard store.scope != "guest", let access = store.memory.ai, access.isOn, isAllowed() else { return }
            let round = round
            func isStillOn() -> Bool { self.round == round && self.store().scope == store.scope && store.memory.ai?.isOn == true }
            do {
                if !access.pending.isEmpty {
                    let locks = try await client.listsPrivate(access.pending)
                    guard isStillOn() else { return }
                    store.change { memory in
                        memory.ai?.saved = locks
                        // A tap made meanwhile is still to be saved.
                        for (id, state) in access.pending where memory.ai?.pending[id] == state { memory.ai?.pending[id] = nil }
                    }
                }
                guard store.memory.ai?.needsReview != true else { isUnsaved = false; return }
                let menu = Self.menu(places(), memory: store.memory)
                // Which lists and what of them, whatever their order: using a list isn't a reason to send it again.
                let text = String(decoding: try JSONSerialization.data(withJSONObject: menu.sorted { $0.id < $1.id }.map(\.json),
                                                                       options: .sortedKeys), as: UTF8.self)
                let held = store.memory.ai
                let isOld = held?.sentDay.map { today() - $0 >= MenuList.resendAfter } ?? false
                if held?.hasMenu != false, text != held?.sent || isOld, !(menu.isEmpty && held?.sent == nil) {
                    let leftOut = try await client.listsMenu(menu)
                    guard isStillOn() else { return }
                    let day = today()
                    store.change {
                        $0.ai?.sent = text
                        $0.ai?.sentDay = day
                        for (id, why) in leftOut where why == "shared" || why == "sensitive" {
                            var held = $0.ai?.heldBack ?? [:]
                            held[id] = why
                            $0.ai?.heldBack = held
                        }
                    }
                }
                isUnsaved = false
            } catch is CancellationError {
                return
            } catch {
                guard isStillOn() else { return }
                if case .consentRequired? = error as? AskFailure { return endedElsewhere(store) }
                isUnsaved = true
                return
            }
        } while syncsAgain
    }

    // MARK: The one suggestion

    /// A capture for which no list was offered, or the person chose one that wasn't.
    func noteMiss() {
        let store = store()
        guard store.scope != "guest", isAllowed(), store.memory.ai?.isOn != true, store.memory.ai?.offer == nil else { return }
        store.change { $0.ai = $0.ai ?? AIListState(); $0.ai?.offer = "due" }
        refresh()
    }

    /// Where the suggestion is due: asks the server whether there is anything to offer.
    func checkOffer() async {
        refresh()
        if isOfferDue, isAvailable == nil { await load() }
    }

    func dismissOffer() {
        store().change { $0.ai?.offer = "done" }
        refresh()
    }

    /// Has the phone's model look at the lists that want it, one at a time. Cancelled when the app leaves the screen or something is
    /// changed (`ListAboutWatch`): what wasn't finished is taken up the next time.
    func describe() async {
        let store = store()
        guard store.scope != "guest", isAllowed(), !isReading, describer.state(locale) == .ready else { return refresh() }
        takeOver(store)
        guard store.memory.offOnPhone != true else { return refresh() }
        let pending = Self.toDescribe(places(), memory: store.memory)
        guard !pending.isEmpty else { return refresh() }
        if store.memory.about == nil { store.change { $0.startAbout(onPhone: true) } }
        refresh()
        let round = round
        isReading = true
        defer { isReading = false; refresh() }
        for (id, name, list, stage) in pending {
            guard !Task.isCancelled, describer.state(locale) == .ready else { return }
            // Locked since the round began: the model doesn't get it.
            let now = places()
            if Self.readable(now).contains(where: { $0.id == id && Self.isLeftOut($0.list, id: id, scope: now.scope, memory: store.memory) }) {
                continue
            }
            var description: ListDescription?
            do {
                let said = try await describer.describe(list, locale: locale)
                description = ListDescription(line: said.line, words: said.words, of: list, locale: locale)
            } catch is ListDescriberBusy {
                return
            } catch {}   // a refusal: the list is marked as looked at, so it isn't asked about again until it changes
            guard !Task.isCancelled, isCurrent(store, round) else { return }
            store.change { $0.about?.describe(id, named: name, as: description, stage: stage) }
        }
    }

    private func withdraw(_ store: FilingMemoryStore) async {
        guard !isChanging else { return }
        isChanging = true
        defer { isChanging = false }
        guard let status = try? await client.listsConsent(version: nil), !status.status.consent, store.memory.withdrawsAbout == true else { return }
        store.change { $0.withdrawsAbout = nil }
    }

    /// Reads what is still to be read, then brings the server's locks and menu up to date.
    func run(byHand: Bool = false) async {
        let store = store()
        guard store.memory.ai != nil || store.memory.about != nil || store.memory.withdrawsAbout == true || isAllowed() else { return }
        takeOver(store)
        refresh()
        guard store.scope != "guest" else { return }
        if store.memory.withdrawsAbout == true { await withdraw(store) }
        await read(store, byHand: byHand)
        await sync()
    }

    /// `batch` lists at a time. The first refusal ends the round, and nothing more is asked by itself that day (`byHand`: the
    /// person's own tap may).
    private func read(_ store: FilingMemoryStore, byHand: Bool) async {
        // Not before Done on Private Lists, and never item names under a notice that didn't say they are sent.
        guard !isReading, !onPhone, let access = store.memory.ai, access.isOn, access.needsReview != true, access.toldItems == true,
              let about = store.memory.about, about.onPhone != true,
              isAllowed(), byHand || about.stopped?.day != today() else { return }
        let pending = Self.toRead(places(), about: about, memory: store.memory, today: byHand ? .min : today())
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
        store.change {
            $0.ai?.isOn = false
            $0.ai?.sent = nil
            $0.ai?.needsReview = nil
            if $0.about?.onPhone != true { $0.endAbout() }
        }
        refresh()
        message = ListAboutText.endedElsewhere
    }

    /// What is on this device, again. Asks nothing of the server.
    func refresh() {
        let store = store()
        checkNames(store)
        forgetPrivate(store)
        let memory = store.memory
        let read = memory.about?.lists.values.filter { !$0.words.isEmpty }.count ?? 0
        phone = describer.state(locale)
        onPhone = phone == .ready || phone == .preparing && (memory.about == nil || memory.about?.onPhone == true)
        let access = memory.ai.flatMap { $0.isOn && store.scope != "guest" ? $0 : nil }
        isOn = access != nil
        isPhoneOn = onPhone && memory.offOnPhone != true
        isOfferDue = memory.ai?.offer == "due" && !isOn
        needsReview = access?.needsReview == true
        lists = []
        if let access {
            let places = places()
            lists = Self.readable(places).map { id, list in
                var lock = Self.lock(list, id: id, scope: places.scope, memory: memory)
                // Not while it is on its way: only once it didn't get there.
                lock.isUnsaved = lock.isUnsaved && isUnsaved
                return ListAccess(id: id, name: list.name, lock: lock,
                                  automatic: Self.automatic(list, id: id, memory: memory))
            }.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        } else {
            isUnsaved = false
        }
        if onPhone {
            stopped = stopped == "offline" ? stopped : nil
            counts = (read, isPhoneOn && phone == .ready ? Self.toDescribe(places(), memory: memory).count : 0)
        } else if let access, access.needsReview != true, access.toldItems == true, let about = memory.about, about.onPhone != true {
            if stopped != "offline" { stopped = about.stopped?.reason }
            counts = (read, Self.toRead(places(), about: about, memory: memory, today: .min).count)
        } else {
            if stopped != "offline" { stopped = nil }
            counts = (read, 0)
        }
    }

    var privateIDs: Set<String> { Set(lists.filter(\.lock.isOn).map(\.id)) }

    /// Language and region, as the server takes them.
    private var tag: String {
        let language = locale.language.languageCode?.identifier ?? "en"
        return locale.region.map { "\(language)-\($0.identifier)" } ?? language
    }
}

/// One list on the Private Lists page.
nonisolated struct ListAccess: Equatable, Identifiable, Sendable {
    var id: String
    var name: String
    var lock: ListLock
    /// Why it would be private by itself: unlocking one of these is confirmed first.
    var automatic: ListLockReason?
}

/// When the phone's model looks at the lists: while the app is in front and nothing has been changed for a while, so never beside
/// something the person is doing. Any change starts the wait again, and leaving the app ends it.
@MainActor
final class ListAboutWatch {
    static let shared = ListAboutWatch {
        await ListAboutReader.shared.describe()
        await ListAboutReader.shared.run()
    }

    private let quiet: Duration
    private let isSaving: @MainActor () -> Bool
    private let describe: @MainActor () async -> Void
    /// Set by the app as it comes and goes. Behind, nothing runs.
    var isFront = true {
        didSet { if !isFront { stop() } }
    }
    private var task: Task<Void, Never>?
    private var observer: (any NSObjectProtocol)?

    init(quiet: Duration = .seconds(15), isSaving: @escaping @MainActor () -> Bool = { ProcessInfo.processInfo.isLowPowerModeEnabled },
         describe: @escaping @MainActor () async -> Void) {
        self.quiet = quiet
        self.isSaving = isSaving
        self.describe = describe
    }

    func start() {
        guard isFront else { return }
        if observer == nil {
            observer = NotificationCenter.default.addObserver(forName: ModelContext.didSave, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.wait() }
            }
        }
        wait()
    }

    private func stop() {
        task?.cancel()
        task = nil
        if let observer { NotificationCenter.default.removeObserver(observer) }
        observer = nil
    }

    private func wait() {
        task?.cancel()
        task = Task { [quiet, isSaving, describe] in
            try? await Task.sleep(for: quiet)
            // Low Power Mode asks for less of everything that can wait.
            if !Task.isCancelled, !isSaving() { await describe() }
        }
    }
}

/// Every word of these settings. Keep the notice in step with web/src/pages/Legal.tsx and Android's strings_list_about.xml; a
/// changed notice needs a new `ListAboutReader.noticeVersion` and the server's `consent_version`.
nonisolated enum ListAboutText {
    // The switch and its notice.
    static let title = "Let the AI See My Lists" // OWNER REVIEW
    static let noticeTitle = "Let the AI See Your Lists?" // OWNER REVIEW
    private static let noticeStart = "To suggest the right list, ClearList shares the names of your lists, and a few words on what each is for, with Anthropic, our AI provider, when it reads something you capture. " // OWNER REVIEW
    /// Only where Haiku describes lists.
    private static let noticeItems = "To learn what a list is for, it also sends the list's name and up to 12 of its item names once, and again if you rename it. " // OWNER REVIEW
    private static let noticeEnd = "Shared lists and lists that look sensitive start as Private. Lists you mark Private are left out, and so are lists kept only on this phone. What they say may be shared with Anthropic, including any health or other sensitive details. By continuing, you consent to this. You can turn it off here at any time, and what was learned is then removed." // OWNER REVIEW

    static func notice(phoneDescribes: Bool) -> String {
        noticeStart + (phoneDescribes ? "" : noticeItems) + noticeEnd
    }
    static let agree = "Continue" // OWNER REVIEW
    static let off = "Off by default. Turn it on so ClearList can suggest the right list for what you capture." // OWNER REVIEW
    static let unreachable = "ClearList can't be reached. Check your connection." // OWNER REVIEW
    static let endedElsewhere = "This was turned off, because your agreement is no longer in place. What was learned was removed." // OWNER REVIEW
    static let replaced = "This replaces an earlier setting, so it is off until you turn it on. What was learned was removed." // OWNER REVIEW
    static let tryAgain = "Try Again" // OWNER REVIEW

    // The phone's own reading.
    static let phoneTitle = "Learn My Lists on This iPhone" // OWNER REVIEW
    static let onPhone = "Done on this iPhone. Nothing is sent." // OWNER REVIEW
    static let offOnPhone = "Off. Your iPhone can learn what your lists are for without sending anything." // OWNER REVIEW
    static let preparing = "Apple Intelligence is still getting ready. Then this is done on your iPhone, without sending anything." // OWNER REVIEW
    static let switchedOff = "If you turn on Apple Intelligence in the Settings app, your iPhone can learn what your lists are for without sending anything." // OWNER REVIEW

    // Private lists.
    static let privateTitle = "Private Lists" // OWNER REVIEW
    static let privateToggle = "Private" // OWNER REVIEW
    static let privateFooter = "A private list's name and items are left out when the AI suggests a list. It still gets suggestions from what you file there, worked out on this iPhone." // OWNER REVIEW
    static let privateMark = "Private" // OWNER REVIEW
    static let unlock = "Unlock" // OWNER REVIEW
    static let notSavedLock = "Couldn't save, so this list isn't locked yet. ClearList tries again." // OWNER REVIEW
    static let notSavedUnlock = "Couldn't save, so this list is still private. ClearList tries again." // OWNER REVIEW

    static func unlockTitle(_ name: String) -> String { "Let the AI See “\(name)”?" } // OWNER REVIEW

    static func unlockMessage(_ reason: ListLockReason?, sendsItems: Bool) -> String {
        let sent = sendsItems
            ? "Its name, a few words on what it is for and up to 12 of its item names may be shared with Anthropic" // OWNER REVIEW
            : "Its name and a few words on what it is for may be shared with Anthropic" // OWNER REVIEW
        return reason == .shared
            ? "Other people's words are on this list too. " + sent + "." // OWNER REVIEW
            : "It looks like it is about health, identity, bank or legal matters. " + sent + ", including any health or other sensitive details." // OWNER REVIEW
    }

    static func reason(_ lock: ListLock) -> String {
        if lock.isUnsaved { return lock.isOn ? notSavedUnlock : notSavedLock }
        switch (lock.isOn, lock.reason) {
        case (true, .shared): return "Private because it is shared with other people." // OWNER REVIEW
        case (true, .sensitive): return "Private because it looks sensitive: health, identity, bank or legal matters." // OWNER REVIEW
        case (true, .renamed): return "Someone renamed this list, so it's private again." // OWNER REVIEW
        case (true, .onlyHere): return "Private because it is kept only on this phone. It stays private." // OWNER REVIEW
        case (true, _): return "You made this private." // OWNER REVIEW
        case (false, nil): return "The AI can see this list's name and what it is for." // OWNER REVIEW
        case (false, _): return "You let the AI see this one." // OWNER REVIEW
        }
    }

    // The look at the lists before anything goes.
    static let reviewTitle = "Choose What Stays Private" // OWNER REVIEW
    static let reviewBody = "Lists marked Private are left out. The names of your other lists are shared when you tap Done." // OWNER REVIEW
    static let reviewDone = "Done" // OWNER REVIEW
    static let reviewWaiting = "On. Nothing is shared until you tap Done." // OWNER REVIEW

    // What a list is for.
    static let forTitle = "What This List Is For" // OWNER REVIEW
    static let ownWords = "Say It in Your Words" // OWNER REVIEW
    static let remove = "Remove" // OWNER REVIEW

    static func purposeSeen(shared: Bool) -> String {
        "Used to suggest where new things go. It may be shared with Anthropic with this list's name." // OWNER REVIEW
            + (shared ? " Everyone on the list can read it." : "") // OWNER REVIEW
    }

    // The one suggestion.
    static let suggested = "Suggested" // OWNER REVIEW
    static let offer = "ClearList can suggest the right list more often if the AI can see your list names. You choose which lists stay private." // OWNER REVIEW
    static let offerAccept = "See What's Shared" // OWNER REVIEW
    static let offerDismiss = "Dismiss" // OWNER REVIEW

    // Ask ClearList.
    static let askPrivate = "That list is private. Choose it to include it." // OWNER REVIEW

    static func phoneState(isOn: Bool, isPreparing: Bool, isReading: Bool, read: Int, waiting: Int) -> String {
        if !isOn { return offOnPhone }
        if isPreparing { return preparing }
        return onPhone + " " + (isReading ? "Reading your lists…" : learned(read, waiting)) // OWNER REVIEW
    }

    static func notTurnedOn(_ failure: AskFailure) -> String {
        switch failure {
        case .unreachable: return "ClearList couldn't be reached, so this stays off. Check your connection and try again." // OWNER REVIEW
        case .rejected: return "Update ClearList to turn this on." // OWNER REVIEW
        case .unavailable: return "This isn't available on your account yet." // OWNER REVIEW
        default: return "ClearList couldn't turn this on. Try again." // OWNER REVIEW
        }
    }

    /// The line under the switch.
    static func state(isOn: Bool, isReading: Bool, stopped: String?, isUnsaved: Bool, seen: Int, kept: Int,
                      needsReview: Bool = false) -> String {
        guard isOn else { return stopped == "offline" ? unreachable : off }
        if needsReview { return reviewWaiting }
        if isUnsaved || stopped == "offline" { return "On. ClearList couldn't reach the server, so your latest changes aren't saved yet." } // OWNER REVIEW
        let lists = seen == 1 ? "The AI can see 1 list." : "The AI can see \(seen) lists." // OWNER REVIEW
        let state = "On. \(lists) \(kept == 1 ? "1 is private." : "\(kept) are private.")" // OWNER REVIEW
        if isReading { return state + " Reading your lists…" } // OWNER REVIEW
        switch stopped {
        case "limit": return state + " This month's readings are used up. The rest are read later." // OWNER REVIEW
        case "paused": return state + " AI reading is paused. ClearList tries again another day." // OWNER REVIEW
        case "unavailable": return state + " Reading isn't available just now." // OWNER REVIEW
        case "failed": return state + " Some lists couldn't be read. ClearList tries again another day." // OWNER REVIEW
        default: return state
        }
    }

    private static func learned(_ read: Int, _ waiting: Int) -> String {
        let done = read == 0 ? "Nothing learned yet." : read == 1 ? "Learned what 1 list is for." : "Learned what \(read) lists are for." // OWNER REVIEW
        return waiting == 0 ? done : done + " More to read: \(waiting)." // OWNER REVIEW
    }
}
