//
//  ServicesScanStore.swift
//  Clearlist
//
//  AI receipt-scan allowance and scan packs. Each signed-in account gets a free
//  monthly allowance (the server counts it); scan packs are StoreKit 2
//  consumables whose credits the server grants after verifying the purchase
//  with the App Store. A transaction is finished only once the server has
//  recorded it, so a purchase made while the server can't verify it is retried
//  rather than lost.
//

import Foundation
import Combine
import StoreKit

// MARK: - Balance

/// The account's AI scan allowance as the server reports it.
struct ScanBalance: Decodable, Equatable {
    var freeScansRemaining: Int
    var freeScansPerMonth: Int
    var scanCredits: Int
    /// The first instant of next month (UTC), when the free allowance resets.
    var resetsAt: Date?

    static let defaultFreeScansPerMonth = 30

    var scansLeft: Int { freeScansRemaining + scanCredits }

    init(freeScansRemaining: Int, freeScansPerMonth: Int = defaultFreeScansPerMonth, scanCredits: Int, resetsAt: Date?) {
        self.freeScansPerMonth = max(0, freeScansPerMonth)
        self.freeScansRemaining = max(0, freeScansRemaining)
        self.scanCredits = max(0, scanCredits)
        self.resetsAt = resetsAt
    }

    private enum CodingKeys: String, CodingKey {
        case freeScansRemaining, freeScansPerMonth, scanCredits, resetsAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            freeScansRemaining: try c.decode(Int.self, forKey: .freeScansRemaining),
            freeScansPerMonth: try c.decodeIfPresent(Int.self, forKey: .freeScansPerMonth) ?? Self.defaultFreeScansPerMonth,
            scanCredits: try c.decodeIfPresent(Int.self, forKey: .scanCredits) ?? 0,
            resetsAt: SupabaseTimestamp.parse(try c.decodeIfPresent(String.self, forKey: .resetsAt))
        )
    }

    /// `clearlist_scan_balance` answers with one object; a set-returning
    /// version would answer with a one-row array.
    static func decodeRPC(_ data: Data) throws -> ScanBalance {
        let decoder = JSONDecoder()
        if let balance = try? decoder.decode(ScanBalance.self, from: data) { return balance }
        guard let row = try decoder.decode([ScanBalance].self, from: data).first else {
            throw SupabaseError.decodingFailed("clearlist_scan_balance returned no row")
        }
        return row
    }

    /// When the free allowance next resets: the server's date, or the first of
    /// next month (UTC) when an older server didn't send one.
    func resetDate(now: Date = .now) -> Date {
        resetsAt ?? Self.startOfNextMonthUTC(after: now)
    }

    static func startOfNextMonthUTC(after date: Date) -> Date {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = .gmt
        let month = utc.dateInterval(of: .month, for: date)
        return month?.end ?? date
    }
}

/// The server refused an AI scan because the free allowance and scan credits
/// are both used up (HTTP 402 `scan_limit`).
struct ScanLimitError: LocalizedError {
    let balance: ScanBalance
    let message: String

    var errorDescription: String? { message }

    /// The typed refusal for a 402 `scan_limit` body; nil for anything else.
    @MainActor static func from(status: Int, data: Data) -> ScanLimitError? {
        struct Body: Decodable { let code: String?; let error: String? }
        guard status == 402,
              let body = try? JSONDecoder().decode(Body.self, from: data),
              body.code == "scan_limit" else { return nil }
        let balance = (try? JSONDecoder().decode(ScanBalance.self, from: data))
            ?? ScanBalance(freeScansRemaining: 0, scanCredits: 0, resetsAt: nil)
        let message = body.error.flatMap { $0.isEmpty ? nil : $0 }
            ?? "You've used your \(balance.freeScansPerMonth) free AI scans this month."
        return ScanLimitError(balance: balance, message: message)
    }
}

// MARK: - Display text

enum ScanBalanceText {
    /// "23 of 30 free · 12 extra" (extra omitted when there are no credits).
    static func summary(_ balance: ScanBalance, thisMonth: Bool = false) -> String {
        var text = "\(balance.freeScansRemaining) of \(balance.freeScansPerMonth) free"
        if thisMonth { text += " this month" }
        if balance.scanCredits > 0 { text += " · \(balance.scanCredits) extra" }
        return text
    }

    /// The scanner's line: "AI scans left: 23 free · 12 extra".
    static func scannerLine(_ balance: ScanBalance) -> String {
        guard balance.scansLeft > 0 else { return "No AI scans left this month" }
        var text = "AI scans left: \(balance.freeScansRemaining) free"
        if balance.scanCredits > 0 { text += " · \(balance.scanCredits) extra" }
        return text
    }

    /// The scan-packs screen's heading.
    static func headline(_ balance: ScanBalance?, outOfScans: Bool, signedIn: Bool) -> (title: String, detail: String?) {
        let perMonth = balance?.freeScansPerMonth ?? ScanBalance.defaultFreeScansPerMonth
        guard signedIn else { return ("\(perMonth) free AI scans a month", "Sign in to read receipts with AI.") }
        if (balance?.scansLeft ?? (outOfScans ? 0 : nil)) == 0 {
            return ("You've used your \(perMonth) free AI scans this month",
                    "Buy a scan pack to keep using AI, or scan on this device for free.")
        }
        guard let balance else { return ("AI receipt scans", "\(perMonth) free every month") }
        return ("\(balance.scansLeft) AI scan\(balance.scansLeft == 1 ? "" : "s") left", summary(balance, thisMonth: true))
    }

    /// "Resets 1 Nov". The allowance follows the UTC calendar month, so the
    /// date is the UTC one (shown in the reader's language).
    static func resets(_ balance: ScanBalance, now: Date = .now, locale: Locale = .current) -> String {
        let style = Date.FormatStyle(locale: locale, calendar: Calendar(identifier: .gregorian), timeZone: .gmt)
            .day().month(.abbreviated)
        return "Resets \(balance.resetDate(now: now).formatted(style))"
    }
}

// MARK: - Purchase rules

enum ScanPurchase {
    /// Credits per pack, for display; the server's product table decides what is granted.
    static let credits: [String: Int] = [
        "com.mwbm.Clearlist.scans10": 10,
        "com.mwbm.Clearlist.scans50": 50
    ]
    static var productIDs: [String] { credits.keys.sorted() }

    /// Packs belong to the Supabase account: purchases carry its user id, which
    /// the server checks before granting credits.
    static func appAccountToken(forUserID userID: String?) -> UUID? {
        userID.flatMap(UUID.init(uuidString:))
    }

    enum Eligibility: Equatable {
        case redeem
        /// Refunded or revoked: nothing to grant, finish it.
        case revoked
        /// Bought by another Clearlist account; kept for when it signs in here.
        case otherAccount
        case signedOut
        case notAScanPack
    }

    static func eligibility(productID: String, appAccountToken: UUID?, isRevoked: Bool,
                            currentUserID: String?) -> Eligibility {
        guard credits[productID] != nil else { return .notAScanPack }
        if isRevoked { return .revoked }
        guard let user = Self.appAccountToken(forUserID: currentUserID) else { return .signedOut }
        if let appAccountToken, appAccountToken != user { return .otherAccount }
        return .redeem
    }
}

/// What a redemption attempt means for the transaction.
enum ScanRedemption {
    enum Outcome: Equatable {
        case granted(creditsAdded: Int, scanCredits: Int, alreadyRedeemed: Bool)
        case revoked
        /// The server has no App Store connection yet (503 `store_unconfigured`).
        case storeUnconfigured
        case offline
        case rejected(status: Int, message: String)
        case failed(String)
        case signedOut
        case otherAccount
        case notAScanPack
        case inProgress

        /// Only a server-recorded grant (or a refund) ends a transaction; anything
        /// else leaves it unfinished so StoreKit offers it again later.
        var finishesTransaction: Bool {
            switch self {
            case .granted, .revoked: return true
            default: return false
            }
        }
    }

    static func outcome(status: Int, data: Data) -> Outcome {
        struct Granted: Decodable { let creditsAdded: Int?; let scanCredits: Int?; let alreadyRedeemed: Bool? }
        struct Failure: Decodable { let code: String?; let error: String? }
        if status == 200 {
            guard let body = try? JSONDecoder().decode(Granted.self, from: data), let credits = body.scanCredits else {
                return .failed("The server's reply couldn't be read.")
            }
            return .granted(creditsAdded: max(0, body.creditsAdded ?? 0), scanCredits: max(0, credits),
                            alreadyRedeemed: body.alreadyRedeemed ?? false)
        }
        let failure = try? JSONDecoder().decode(Failure.self, from: data)
        if status == 503, failure?.code == "store_unconfigured" { return .storeUnconfigured }
        if status == 410 { return .revoked }
        return .rejected(status: status, message: failure?.error ?? "HTTP \(status)")
    }

    static func outcome(for error: Error) -> Outcome {
        switch error {
        case is URLError: return .offline
        case SupabaseError.notAuthenticated: return .signedOut
        default: return .failed(error.localizedDescription)
        }
    }

    /// What to tell the buyer. `isLocalTest` is an Xcode StoreKit-test purchase,
    /// which the App Store can never confirm to the server.
    static func notice(for outcome: Outcome, isLocalTest: Bool) -> ScanStoreNotice? {
        let unconfirmed = "Purchase received — your scans will be added when the store connection is set up."
        switch outcome {
        case .granted(let added, _, let already):
            if already { return ScanStoreNotice(kind: .success, message: "These scans are already on your account.") }
            return ScanStoreNotice(kind: .success, message: "Added \(added) AI scan\(added == 1 ? "" : "s") to your account.")
        case .revoked:
            return ScanStoreNotice(kind: .error, message: "This purchase was refunded, so no scans were added.")
        case .storeUnconfigured:
            return ScanStoreNotice(kind: .info, message: unconfirmed)
        case .offline:
            return ScanStoreNotice(kind: .info, message: isLocalTest ? unconfirmed
                : "Purchase received — your scans will be added when you're back online.")
        case .rejected(409, _):
            return ScanStoreNotice(kind: .error, message: isLocalTest ? unconfirmed
                : "This purchase belongs to a different Clearlist account. Sign in with that account to use it.")
        case .rejected, .failed:
            return ScanStoreNotice(kind: .info, message: isLocalTest ? unconfirmed
                : "Purchase received, but it couldn't be confirmed yet. We'll try again — or tap Already bought? Refresh.")
        case .signedOut:
            return ScanStoreNotice(kind: .info, message: "Purchase received — sign in to add your scans.")
        case .otherAccount:
            return ScanStoreNotice(kind: .info, message: "This purchase belongs to a different Clearlist account. Sign in with that account to use it.")
        case .notAScanPack, .inProgress:
            return nil
        }
    }
}

struct ScanStoreNotice: Equatable {
    enum Kind { case success, info, error }
    let kind: Kind
    let message: String
}

// MARK: - Store

@MainActor
final class ScanStore: ObservableObject {

    static let shared = ScanStore()

    enum ProductsState: Equatable { case idle, loading, loaded, unavailable(String) }

    @Published private(set) var products: [Product] = []
    @Published private(set) var productsState: ProductsState = .idle
    @Published private(set) var purchasingProductID: String?
    @Published private(set) var isRefreshing = false
    @Published var notice: ScanStoreNotice?
    @Published private var balance: ScanBalance?
    private var balanceScope: String?

    private var updatesTask: Task<Void, Never>?
    private var refreshTask: (lease: AccountLease, task: Task<Void, Never>)?
    private var redeemingIDs: Set<UInt64> = []

    private init() {}

    /// The signed-in account's balance, nil until the server has reported one.
    var currentBalance: ScanBalance? {
        let manager = SupabaseManager.shared
        guard manager.isAuthenticated, balanceScope == manager.accountScope else { return nil }
        return balance
    }

    /// Records a balance the server reported for the account that `lease` belonged to.
    func record(_ balance: ScanBalance?, lease: AccountLease) {
        guard let balance, lease == SupabaseManager.shared.accountLease else { return }
        self.balance = balance
        balanceScope = lease.scope
    }

    // MARK: Transactions

    /// Redeems purchases delivered outside `purchase(_:)` — approvals, other
    /// devices, and transactions left unfinished by an earlier launch. Call once at launch.
    func listenForTransactions() {
        guard updatesTask == nil else { return }
        updatesTask = Task { [weak self] in
            for await update in Transaction.updates {
                guard case .verified(let transaction) = update, let self else { continue }
                let outcome = await self.redeem(transaction)
                if case .granted = outcome { await self.refreshBalance() }
            }
        }
    }

    func purchase(_ product: Product) async {
        guard purchasingProductID == nil else { return }
        let manager = SupabaseManager.shared
        guard let token = ScanPurchase.appAccountToken(forUserID: manager.currentUserId) else {
            notice = ScanStoreNotice(kind: .info, message: "Sign in to buy scan packs — they belong to your Clearlist account.")
            return
        }
        notice = nil
        purchasingProductID = product.id
        defer { purchasingProductID = nil }
        do {
            switch try await product.purchase(options: [.appAccountToken(token)]) {
            case .success(.verified(let transaction)):
                let outcome = await redeem(transaction)
                notice = ScanRedemption.notice(for: outcome, isLocalTest: transaction.environment == .xcode)
                await refreshBalance()
            case .success(.unverified):
                notice = ScanStoreNotice(kind: .error, message: "The App Store couldn't verify this purchase, so no scans were added. Please try again later.")
            case .pending:
                notice = ScanStoreNotice(kind: .info, message: "Waiting for approval. Your scans will be added once the purchase is approved.")
            case .userCancelled:
                break
            @unknown default:
                break
            }
        } catch StoreKitError.userCancelled {
        } catch {
            notice = ScanStoreNotice(kind: .error, message: "The purchase didn't go through: \(error.localizedDescription)")
        }
    }

    /// "Already bought? Refresh": redeems every unfinished pack, then reloads the balance.
    func restore() async {
        guard !isRefreshing else { return }
        isRefreshing = true
        defer { isRefreshing = false }
        notice = nil
        var outcomes: [(ScanRedemption.Outcome, Bool)] = []
        for await result in Transaction.unfinished {
            guard case .verified(let transaction) = result else { continue }
            outcomes.append((await redeem(transaction), transaction.environment == .xcode))
        }
        await refreshBalance()
        let added = outcomes.reduce(0) { total, entry in
            if case .granted(let credits, _, _) = entry.0 { return total + credits }
            return total
        }
        if added > 0 {
            notice = ScanRedemption.notice(for: .granted(creditsAdded: added, scanCredits: 0, alreadyRedeemed: false), isLocalTest: false)
        } else if let pending = outcomes.first(where: { !$0.0.finishesTransaction }) {
            notice = ScanRedemption.notice(for: pending.0, isLocalTest: pending.1)
        } else {
            notice = ScanStoreNotice(kind: .success, message: "You're up to date — no purchases are waiting.")
        }
    }

    private func redeem(_ transaction: Transaction) async -> ScanRedemption.Outcome {
        let manager = SupabaseManager.shared
        switch ScanPurchase.eligibility(productID: transaction.productID,
                                        appAccountToken: transaction.appAccountToken,
                                        isRevoked: transaction.revocationDate != nil,
                                        currentUserID: manager.currentUserId) {
        case .notAScanPack: return .notAScanPack
        case .revoked:
            await transaction.finish()
            return .revoked
        case .signedOut: return .signedOut
        case .otherAccount: return .otherAccount
        case .redeem: break
        }
        guard redeemingIDs.insert(transaction.id).inserted else { return .inProgress }
        defer { redeemingIDs.remove(transaction.id) }
        let lease = manager.accountLease
        let outcome: ScanRedemption.Outcome
        do {
            let reply = try await manager.redeemScanPack(transactionID: String(transaction.id))
            outcome = ScanRedemption.outcome(status: reply.status, data: reply.data)
        } catch {
            outcome = ScanRedemption.outcome(for: error)
        }
        if outcome.finishesTransaction { await transaction.finish() }
        if case .granted(_, let credits, _) = outcome, var updated = currentBalance, lease == manager.accountLease {
            updated.scanCredits = credits
            record(updated, lease: lease)
        }
        return outcome
    }

    // MARK: Balance & products

    /// Scanner and Settings open: redeem anything waiting (e.g. bought while
    /// signed out), then reload the balance.
    func refresh() async {
        guard SupabaseManager.shared.isAuthenticated else { return }
        for await result in Transaction.unfinished {
            guard case .verified(let transaction) = result else { continue }
            _ = await redeem(transaction)
        }
        await refreshBalance()
    }

    /// One balance request at a time; it runs on even if the screen that asked closes.
    func refreshBalance() async {
        let manager = SupabaseManager.shared
        guard manager.isAuthenticated else { return }
        let lease = manager.accountLease
        if let refreshTask, refreshTask.lease == lease { return await refreshTask.task.value }
        let task = Task {
            if let balance = try? await manager.fetchScanBalance() { record(balance, lease: lease) }
        }
        refreshTask = (lease, task)
        await task.value
        if refreshTask?.lease == lease { refreshTask = nil }
    }

    func loadProducts() async {
        guard productsState != .loading, products.isEmpty else { return }
        productsState = .loading
        do {
            let loaded = try await Product.products(for: ScanPurchase.productIDs)
            products = loaded.sorted { $0.price < $1.price }
            productsState = loaded.isEmpty ? .unavailable("Scan packs aren't available right now.") : .loaded
        } catch {
            productsState = .unavailable("Couldn't load scan packs. Check your connection and try again.")
        }
    }
}
