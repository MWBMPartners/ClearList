//
//  ServicesPaymentLinks.swift
//  Clearlist
//
//  Payment links (holiday plan M8, docs/plans/designs/M8-balances.md §5; API_CONTRACT §1.8, §3.19): the
//  signed-in user's own Monzo, PayPal and Revolut handles (their own `clearlist_profiles` row, PATCHed one
//  provider at a time, always by the signed-in id), and co-members' handles read only through
//  `rpc/clearlist_payment_links` for a list the user is on, kept in memory only (other people's details
//  never go to disk), per root list, for 10 minutes, and forgotten on sign-out, account switch and when the
//  user leaves or is removed from the list. ClearList never sees or moves money. Android:
//  `core/data` `PaymentLinksRepository.kt`, the same rules.
//

import Foundation
import Observation

/// One person's handles, as their providers' rules allow (anything else is dropped).
nonisolated struct PaymentHandles: Hashable, Sendable {
    var monzo: String?
    var paypal: String?
    var revolut: String?

    init(monzo: String? = nil, paypal: String? = nil, revolut: String? = nil) {
        self.monzo = monzo
        self.paypal = paypal
        self.revolut = revolut
    }

    subscript(provider: PaymentProvider) -> String? {
        get {
            switch provider {
            case .monzo: return monzo
            case .paypal: return paypal
            case .revolut: return revolut
            }
        }
        set {
            switch provider {
            case .monzo: monzo = newValue
            case .paypal: paypal = newValue
            case .revolut: revolut = newValue
            }
        }
    }

    /// The providers set, in `PaymentProvider` order.
    var providers: [PaymentProvider] { PaymentProvider.allCases.filter { self[$0] != nil } }
    var isEmpty: Bool { providers.isEmpty }

    /// From a row's columns (`prefix` "pay_" for a profile row, "" for the RPC's), keeping only valid handles.
    init(row: [String: Any], prefix: String) {
        self.init()
        for provider in PaymentProvider.allCases {
            if let handle = row[prefix + provider.rawValue] as? String, provider.isValid(handle) { self[provider] = handle }
        }
    }
}

@MainActor @Observable
final class PaymentLinksService {
    static let shared = PaymentLinksService()

    /// The own handles' state in Settings ▸ Payments.
    enum MineState: Equatable {
        case unknown
        case loaded
        /// The server has no M8 migration (400 `42703` / `PGRST204`): "Payment links aren't available yet."
        case unavailable
        /// The read failed (offline, a refusal); try again when the section shows again.
        case failed
    }

    /// What saving a handle did.
    enum SaveResult: Equatable {
        case saved
        /// Not the provider's handle: the rule shows under the field and nothing was sent.
        case invalid
        /// "Couldn't save your payment link. Try again." (an empty reply, a `23514`, the network).
        case failed
        /// The server has no payment links yet.
        case unavailable
    }

    /// Co-members' links are kept this long (§5.2).
    static let cacheLifetime: TimeInterval = 600

    private(set) var mine = PaymentHandles()
    private(set) var mineState: MineState = .unknown
    /// False once the server said it has no `clearlist_payment_links` (an M7 server, 404 PGRST202): no pay
    /// buttons and no "hasn't added a payment link" for the session.
    private(set) var isAvailable: Bool?

    @ObservationIgnored private let supabase: SupabaseManager
    @ObservationIgnored private let balancesAvailable: () -> Bool?
    @ObservationIgnored private let now: () -> Date
    /// Per list: when the links were read, and each member's (lowercase user id). Memory only.
    @ObservationIgnored private var cache: [UUID: (read: Date, links: [String: PaymentHandles])] = [:]

    private convenience init() {
        self.init(supabase: .shared, balancesAvailable: { SharedBills.shared.balancesAvailable })
    }

    /// Tests pass their own manager, the balances probe's answer and a clock.
    init(supabase: SupabaseManager, balancesAvailable: @escaping () -> Bool?, now: @escaping () -> Date = Date.init) {
        self.supabase = supabase
        self.balancesAvailable = balancesAvailable
        self.now = now
    }

    // MARK: Your own (Settings ▸ Payments, §5.1)

    /// Reads the signed-in user's handles.
    func loadMine() async {
        guard supabase.isAuthenticated, !supabase.hasPendingAccountDeletion else { return }
        let lease = supabase.accountLease
        guard let reply = try? await request({ try await self.supabase.fetchPaymentHandles() }), lease == supabase.accountLease else {
            if lease == supabase.accountLease { mineState = .failed }
            return
        }
        if Self.isMissingSchema(reply) {
            mineState = .unavailable
            return
        }
        guard (200..<300).contains(reply.status) else {
            mineState = .failed
            return
        }
        mine = BillWire.rows(reply.data).first.map { PaymentHandles(row: $0, prefix: "pay_") } ?? PaymentHandles()
        mineState = .loaded
    }

    /// Saves one handle from what was typed or pasted (`PaymentLinks.normalise`): a handle, or `null` to
    /// clear it. Nothing is sent for an invalid one.
    func set(_ provider: PaymentProvider, handle input: String) async -> SaveResult {
        let value: String?
        switch PaymentLinks.normalise(provider, input) {
        case .invalid: return .invalid
        case .cleared: value = nil
        case .handle(let handle): value = handle
        }
        guard supabase.isAuthenticated, !supabase.hasPendingAccountDeletion else { return .failed }
        let lease = supabase.accountLease
        guard let reply = try? await request({ try await self.supabase.setPaymentHandle(provider, handle: value) }),
              lease == supabase.accountLease else { return .failed }
        if Self.isMissingSchema(reply) {
            mineState = .unavailable
            return .unavailable
        }
        guard (200..<300).contains(reply.status), let row = BillWire.rows(reply.data).first else { return .failed }
        mine = PaymentHandles(row: row, prefix: "pay_")
        mineState = .loaded
        return .saved
    }

    // MARK: Co-members' (§5.2)

    /// The handles of the members of `listID`'s tree who set one (the caller included), by lowercase user id:
    /// from memory when read in the last 10 minutes, else from the RPC. Pass the scope's root list. Nil when
    /// there's nothing to show: the server has no balances or no RPC, the user isn't on the list, or no
    /// answer came (asked again next time).
    func links(listID: UUID) async -> [String: PaymentHandles]? {
        if let held = cachedLinks(listID: listID) { return held }
        guard isAvailable != false, balancesAvailable() == true, supabase.isAuthenticated, !supabase.hasPendingAccountDeletion else {
            return nil
        }
        let lease = supabase.accountLease
        guard let reply = try? await request({ try await self.supabase.fetchPaymentLinks(listID: listID) }),
              lease == supabase.accountLease else { return nil }
        if reply.status == 404, BillWire.errorCode(reply.data) == "PGRST202" {
            isAvailable = false
            return nil
        }
        if reply.status == 403 || BillWire.errorCode(reply.data) == "42501" {
            cache[listID] = (now(), [:])   // none for that list
            return nil
        }
        guard (200..<300).contains(reply.status) else { return nil }
        isAvailable = true
        var links: [String: PaymentHandles] = [:]
        for row in BillWire.rows(reply.data) {
            guard let user = BillWire.lowerID(row["user_id"]) else { continue }
            let handles = PaymentHandles(row: row, prefix: "")
            if !handles.isEmpty { links[user] = handles }
        }
        cache[listID] = (now(), links)
        return links
    }

    /// The links read for `listID` in the last 10 minutes, without asking.
    func cachedLinks(listID: UUID) -> [String: PaymentHandles]? {
        guard let held = cache[listID], now().timeIntervalSince(held.read) < Self.cacheLifetime else { return nil }
        return held.links
    }

    /// Lists the user is no longer on: their members' links go.
    func forget(listIDs: [UUID]) {
        for id in listIDs { cache[id] = nil }
    }

    /// Sign-out, an account switch or deletion: nothing of the old account's stays.
    func resetForAccountTransition() {
        cache = [:]
        mine = PaymentHandles()
        mineState = .unknown
        isAvailable = nil
    }

    // MARK: Internals

    /// One request, refreshing the session once on a 401.
    private func request(_ send: () async throws -> (status: Int, data: Data)) async throws -> (status: Int, data: Data) {
        let reply = try await send()
        guard reply.status == 401 else { return reply }
        _ = try await supabase.refreshSession()
        return try await send()
    }

    /// A server without `20261107170000`: no such column (400 `42703`, or PostgREST's `PGRST204`).
    private static func isMissingSchema(_ reply: (status: Int, data: Data)) -> Bool {
        let code = BillWire.errorCode(reply.data)
        return (400..<500).contains(reply.status) && (code == "42703" || code == "PGRST204")
    }
}
