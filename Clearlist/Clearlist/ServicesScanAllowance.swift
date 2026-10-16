//
//  ServicesScanAllowance.swift
//  Clearlist
//
//  AI receipt-scan allowance. Each signed-in account gets a number of AI scans
//  per calendar month (UTC), counted by the server; past it, receipts are read
//  on this device until the allowance resets.
//

import Foundation
import Combine

// MARK: - Balance

/// The account's AI scan allowance as the server reports it.
struct ScanBalance: Decodable, Equatable {
    var remaining: Int
    var perMonth: Int
    /// The first instant of next month (UTC), when the allowance resets.
    var resetsAt: Date?

    static let defaultPerMonth = 30

    init(remaining: Int, perMonth: Int = defaultPerMonth, resetsAt: Date?) {
        self.perMonth = max(0, perMonth)
        self.remaining = max(0, remaining)
        self.resetsAt = resetsAt
    }

    private enum CodingKeys: String, CodingKey {
        case remaining = "freeScansRemaining", perMonth = "freeScansPerMonth", resetsAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            remaining: try c.decode(Int.self, forKey: .remaining),
            perMonth: try c.decodeIfPresent(Int.self, forKey: .perMonth) ?? Self.defaultPerMonth,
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

    /// When the allowance next resets: the server's date, or the first of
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

/// The server refused an AI scan because this month's allowance is used up
/// (HTTP 402 `scan_limit`).
struct ScanLimitError: LocalizedError {
    let balance: ScanBalance
    let message: String

    var errorDescription: String? { "\(message) \(ScanBalanceText.resets(balance))." }

    /// The typed refusal for a 402 `scan_limit` body; nil for anything else.
    @MainActor static func from(status: Int, data: Data) -> ScanLimitError? {
        struct Body: Decodable { let code: String?; let error: String? }
        guard status == 402,
              let body = try? JSONDecoder().decode(Body.self, from: data),
              body.code == "scan_limit" else { return nil }
        let balance = (try? JSONDecoder().decode(ScanBalance.self, from: data))
            ?? ScanBalance(remaining: 0, resetsAt: nil)
        let message = body.error.flatMap { $0.isEmpty ? nil : $0 }
            ?? "You've used your \(balance.perMonth) free AI scans this month."
        return ScanLimitError(balance: balance, message: message)
    }
}

// MARK: - Display text

enum ScanBalanceText {
    /// "23 of 30 left this month".
    static func summary(_ balance: ScanBalance) -> String {
        "\(balance.remaining) of \(balance.perMonth) left this month"
    }

    /// The scanner's line: "AI scans: 23 of 30 left this month", or when none
    /// are left, "No AI scans left · Resets 1 Nov".
    static func scannerLine(_ balance: ScanBalance, now: Date = .now) -> String {
        guard balance.remaining > 0 else { return "No AI scans left · \(resets(balance, now: now))" }
        return "AI scans: \(summary(balance))"
    }

    /// "Resets 1 Nov". The allowance follows the UTC calendar month, so the
    /// date is the UTC one (shown in the reader's language).
    static func resets(_ balance: ScanBalance, now: Date = .now, locale: Locale = .current) -> String {
        let style = Date.FormatStyle(locale: locale, calendar: Calendar(identifier: .gregorian), timeZone: .gmt)
            .day().month(.abbreviated)
        return "Resets \(balance.resetDate(now: now).formatted(style))"
    }
}

// MARK: - Allowance

@MainActor
final class ScanAllowance: ObservableObject {

    static let shared = ScanAllowance()

    @Published private var balance: ScanBalance?
    private var balanceScope: String?
    private var refreshTask: (lease: AccountLease, task: Task<Void, Never>)?

    private init() {}

    /// The signed-in account's allowance, nil until the server has reported one.
    var current: ScanBalance? {
        let manager = SupabaseManager.shared
        guard manager.isAuthenticated, balanceScope == manager.accountScope else { return nil }
        return balance
    }

    /// Records an allowance the server reported for the account that `lease` belonged to.
    func record(_ balance: ScanBalance?, lease: AccountLease) {
        guard let balance, lease == SupabaseManager.shared.accountLease else { return }
        self.balance = balance
        balanceScope = lease.scope
    }

    /// One request at a time; it runs on even if the screen that asked closes.
    func refresh() async {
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
}
