//
//  UtilitiesBalanceText.swift
//  Clearlist
//
//  The sentences of the Balances screen and the Settle Up sheet (holiday plan M8,
//  docs/plans/designs/M8-balances.md §9.3, §9.4, §9.9) from a ledger, the people's names and the home
//  currency. Pure, and the same on Android (`BalanceText.kt`).
//

import Foundation

/// Who is who in a balance: "You" for the device's user; a member by the list's name for them, else the
/// newest name stamped on their bills, else "Member"; a guest by their spelling; "Former members" pooled.
nonisolated struct BalanceNames: Sendable {
    /// The device's user's key: `m:<my id>` on shared scopes, `me` on personal ones.
    var myKey: String
    /// The list's (trip root's) members' names, by lowercase user id (`BillNames.members`).
    var members: [String: String]
    /// The lowercase user ids still on the list, or nil when unknown (then nobody reads "Left the list").
    var onList: Set<String>?

    init(myKey: String, members: [String: String] = [:], onList: Set<String>? = nil) {
        self.myKey = myKey
        self.members = Dictionary(members.map { ($0.key.lowercased(), $0.value) }, uniquingKeysWith: { first, _ in first })
        self.onList = onList.map { Set($0.map { $0.lowercased() }) }
    }

    func isMe(_ key: String) -> Bool { key == myKey || key == PartyKey.me }

    /// The name to show for `key`.
    func name(_ key: String, in ledger: BalanceLedger) -> String {
        if isMe(key) { return "You" }
        if key == PartyKey.former { return "Former members" }
        if let userID = PartyKey.userID(key) {
            if let name = members[userID].flatMap(Self.nonEmpty) { return name }
            return ledger.parties[key]?.name.flatMap(Self.nonEmpty) ?? "Member"
        }
        return ledger.parties[key]?.name.flatMap(Self.nonEmpty) ?? "Guest"
    }

    /// A member who's no longer on the list ("Left the list"); never me or a guest.
    func hasLeft(_ key: String) -> Bool {
        guard !isMe(key), let userID = PartyKey.userID(key), let onList else { return false }
        return !onList.contains(userID)
    }

    private static func nonEmpty(_ text: String) -> String? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}

nonisolated enum BalanceText {
    @MainActor private static func money(_ minor: Int64, _ currency: String, _ locale: Locale) -> String {
        MinorUnits.text(minor, code: currency, locale: locale)
    }

    // MARK: Summary (§9.3 item 1)

    /// "You're owed £10.00" / "You owe £10.00" for my net in one currency (nil when it's 0).
    @MainActor static func position(_ net: Int64, currency: String, locale: Locale = .current) -> String? {
        if net > 0 { return "You're owed \(money(net, currency, locale))" }
        if net < 0 { return "You owe \(money(-net, currency, locale))" }
        return nil
    }

    /// My position in every currency where it isn't 0, by currency code; [allSettled] when none.
    @MainActor static func summary(_ ledger: BalanceLedger, names: BalanceNames, locale: Locale = .current) -> [String] {
        let lines = ledger.position(of: names.myKey).sorted { $0.key < $1.key }
            .compactMap { position($0.value, currency: $0.key, locale: locale) }
        return lines.isEmpty ? [allSettled] : lines
    }

    static let allSettled = "You're all settled up"

    /// The converted total of my position: "In total you're owed ≈ £x" / "In total you owe ≈ £x" /
    /// "In total you're even". Nil unless I'm owed or owe in at least two currencies and every one of them
    /// converts to `home`.
    @MainActor static func total(_ ledger: BalanceLedger, names: BalanceNames, home: String, table: FxTable?,
                                 locale: Locale = .current) -> String? {
        let mine = ledger.position(of: names.myKey)
        guard mine.count >= 2, let table else { return nil }
        let converted = FxMath.total(mine, to: home, table: table)
        guard converted.missing.isEmpty, let total = converted.total else { return nil }
        if total > 0 { return "In total you're owed ≈ \(money(total, home, locale))" }
        if total < 0 { return "In total you owe ≈ \(money(-total, home, locale))" }
        return "In total you're even"
    }

    // MARK: Settle Up rows (§9.3 item 2)

    /// "You owe Sam £23.40" / "Sam owes you £23.40" / "Sam owes Alex £23.40".
    @MainActor static func row(_ row: BalanceRow, names: BalanceNames, ledger: BalanceLedger, locale: Locale = .current) -> String {
        let amount = money(row.amount, row.currency, locale)
        if names.isMe(row.from) { return "You owe \(names.name(row.to, in: ledger)) \(amount)" }
        if names.isMe(row.to) { return "\(names.name(row.from, in: ledger)) owes you \(amount)" }
        return "\(names.name(row.from, in: ledger)) owes \(names.name(row.to, in: ledger)) \(amount)"
    }

    /// "≈ £8.36": an amount converted to the home currency.
    @MainActor static func converted(_ minor: Int64, home: String, locale: Locale = .current) -> String {
        "≈ \(money(minor, home, locale))"
    }

    /// "about £8.36": the converted amount as VoiceOver reads it (never "≈").
    @MainActor static func convertedSpoken(_ minor: Int64, home: String, locale: Locale = .current) -> String {
        "about \(money(minor, home, locale))"
    }

    static let leftTheList = "Left the list"
    static let everyoneSettled = "Everyone's settled up."

    /// The row's accessibility label (§9.9): its text, then ", about £8.36" and ", Left the list" when they apply.
    @MainActor static func rowLabel(_ row: BalanceRow, names: BalanceNames, ledger: BalanceLedger, convertedMinor: Int64?,
                                    home: String, locale: Locale = .current) -> String {
        var label = self.row(row, names: names, ledger: ledger, locale: locale)
        if let convertedMinor { label += ", " + convertedSpoken(convertedMinor, home: home, locale: locale) }
        if names.hasLeft(row.from) || names.hasLeft(row.to) { label += ", " + leftTheList }
        return label
    }

    /// "balances-transfer-Sam-You-GBP" (`prefix` "balances-transfer" or "balances-settle"): names as displayed.
    static func identifier(_ prefix: String, _ row: BalanceRow, names: BalanceNames, ledger: BalanceLedger) -> String {
        "\(prefix)-\(names.name(row.from, in: ledger))-\(names.name(row.to, in: ledger))-\(row.currency)"
    }

    /// "£23.40 sent, waiting for Sam to confirm": my payment that its recipient hasn't confirmed. Nil for
    /// someone else's (their wording comes with the design's strings).
    @MainActor static func pending(_ payment: PendingPayment, names: BalanceNames, ledger: BalanceLedger,
                                   locale: Locale = .current) -> String? {
        guard names.isMe(payment.from) else { return nil }
        return "\(money(payment.amount, payment.currency, locale)) sent, waiting for \(names.name(payment.to, in: ledger)) to confirm"
    }

    // MARK: Former members (§9.3 item 3)

    /// "Former members owe you £7.00" / "You owe former members £7.00" / "Former members owe Sam £7.00" /
    /// "Sam owes former members £7.00"; `amount` as in `BalanceLedger.former` (positive: they owe the party).
    @MainActor static func former(_ key: String, amount: Int64, currency: String, names: BalanceNames, ledger: BalanceLedger,
                                  locale: Locale = .current) -> String {
        let text = money(amount.magnitude > UInt64(Int64.max) ? .max : Int64(amount.magnitude), currency, locale)
        if names.isMe(key) { return amount > 0 ? "Former members owe you \(text)" : "You owe former members \(text)" }
        let name = names.name(key, in: ledger)
        return amount > 0 ? "Former members owe \(name) \(text)" : "\(name) owes former members \(text)"
    }

    static let formerFooter = "Their accounts were deleted, so this can't be settled in ClearList."

    // MARK: Notes (§9.3 item 4)

    /// "£5.00 still unclaimed isn't counted."
    @MainActor static func unclaimed(_ minor: Int64, currency: String, locale: Locale = .current) -> String {
        "\(money(minor, currency, locale)) still unclaimed isn't counted."
    }

    /// The notes, unclaimed per currency (by code) then the bills without a payer.
    @MainActor static func notes(_ ledger: BalanceLedger, locale: Locale = .current) -> [String] {
        ledger.unclaimed.sorted { $0.key < $1.key }.map { unclaimed($0.value, currency: $0.key, locale: locale) }
            + [noPayer(ledger.noPayer)].compactMap { $0 }
    }

    /// "One bill has no payer, so it isn't counted." / "3 bills have no payer, so they aren't counted."
    static func noPayer(_ count: Int) -> String? {
        if count <= 0 { return nil }
        return count == 1 ? "One bill has no payer, so it isn't counted." : "\(count) bills have no payer, so they aren't counted."
    }

    // MARK: Payments (§9.3 item 5)

    /// "You paid Sam £23.40" / "Sam paid you £23.40" / "Sam paid Alex £23.40".
    @MainActor static func payment(_ settlement: BillSettlementSnapshot, names: BalanceNames, ledger: BalanceLedger,
                                   locale: Locale = .current) -> String {
        let (from, to) = (PartyKey.of(settlement.from), PartyKey.of(settlement.to))
        let amount = money(settlement.amountMinor, settlement.currency, locale)
        if names.isMe(from) { return "You paid \(names.name(to, in: ledger)) \(amount)" }
        if names.isMe(to) { return "\(names.name(from, in: ledger)) paid you \(amount)" }
        return "\(names.name(from, in: ledger)) paid \(names.name(to, in: ledger)) \(amount)"
    }

    /// "Settled together as £27.99" for a converted group's row; nil otherwise.
    @MainActor static func settledTogether(_ settlement: BillSettlementSnapshot, locale: Locale = .current) -> String? {
        guard let minor = settlement.paidMinor, let currency = settlement.paidCurrency else { return nil }
        return "Settled together as \(money(minor, currency, locale))"
    }

    // MARK: Footer (§9.3 item 6)

    static let compliance = "Calculated from the receipts; check before paying."
    /// The footer's caution: quick expenses and recurring bills have no receipt, so when they are all there is, it says "bills".
    static func complianceText(sources: [BillSource]) -> String {
        let receiptless = !sources.isEmpty && sources.allSatisfy { $0 == .expense || $0 == .recurring }
        return receiptless ? "Calculated from the bills; check before paying." : compliance
    }

    /// "Rates from the European Central Bank, 12 Nov 2026".
    @MainActor static func rates(_ table: FxTable, locale: Locale = .current) -> String {
        "Rates from the European Central Bank, \(BillText.dateText(table.date, locale: locale) ?? table.date)"
    }

    /// "No exchange rate for AED, KWD." (nil for none).
    static func noRate(_ codes: [String]) -> String? {
        codes.isEmpty ? nil : "No exchange rate for \(codes.sorted().joined(separator: ", "))."
    }

    // MARK: Settle Up sheet (§9.4)

    /// The sheet's header: "You owe Sam" / "Sam owes you" / "Sam owes Alex".
    static func settleTitle(from: String, to: String, names: BalanceNames, ledger: BalanceLedger) -> String {
        if names.isMe(from) { return "You owe \(names.name(to, in: ledger))" }
        if names.isMe(to) { return "\(names.name(from, in: ledger)) owes you" }
        return "\(names.name(from, in: ledger)) owes \(names.name(to, in: ledger))"
    }

    /// "Enter an amount up to £23.40."
    @MainActor static func amountLimit(_ minor: Int64, currency: String, locale: Locale = .current) -> String {
        "Enter an amount up to \(money(minor, currency, locale))."
    }

    /// "Settle Everything in GBP".
    static func convertToggle(home: String) -> String { "Settle Everything in \(home)" }

    /// One currency's part of a converted plan: "€10.00 ≈ £8.36"; an opposite-direction part with a minus sign.
    @MainActor static func part(_ plan: ConvertedPlan, currency: String, locale: Locale = .current) -> String? {
        guard let own = plan.amounts[currency], let home = plan.parts[currency] else { return nil }
        // Signed from the payer's side, so the parts read as what the payer pays.
        let (ownSigned, homeSigned) = plan.payer == plan.me ? (own, home) : (-own, -home)
        return "\(signed(ownSigned, currency, locale)) ≈ \(signed(homeSigned, plan.paidCurrency, locale))"
    }

    /// "Total £27.99".
    @MainActor static func planTotal(_ plan: ConvertedPlan, locale: Locale = .current) -> String {
        "Total \(money(plan.paid, plan.paidCurrency, locale))"
    }

    /// The Settle Everything toggle's accessibility value (§9.9): its state, then the total ("On, Total £27.99"). A
    /// custom value replaces the switch's own on/off, so the state is said first (the M8 milestone review).
    @MainActor static func convertValue(_ plan: ConvertedPlan, isOn: Bool, locale: Locale = .current) -> String {
        "\(isOn ? "On" : "Off"), \(planTotal(plan, locale: locale))"
    }

    @MainActor private static func signed(_ minor: Int64, _ currency: String, _ locale: Locale) -> String {
        minor < 0 ? "−" + money(-minor, currency, locale) : money(minor, currency, locale)
    }
}
