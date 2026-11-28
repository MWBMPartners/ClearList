//
//  UtilitiesPaymentLinks.swift
//  Clearlist
//
//  Payment links (holiday plan M8, docs/plans/designs/M8-balances.md §2.11): a payee's own Monzo, PayPal
//  or Revolut handle, normalised from whatever was typed or pasted, and the link that opens the provider
//  with the amount where it can carry one. Links are built only from the three fixed https prefixes, so no
//  other host can ever be produced. ClearList never handles the money. Pure, and the same on Android
//  (`PaymentLinks.kt`, which checks the rules character by character).
//

import Foundation

/// A payment provider; the raw values are the `clearlist_profiles.pay_<provider>` column suffixes.
nonisolated enum PaymentProvider: String, CaseIterable, Sendable {
    case monzo
    case paypal
    case revolut

    /// The provider's name, as text only (never a logo).
    var name: String {
        switch self {
        case .monzo: return "Monzo"
        case .paypal: return "PayPal"
        case .revolut: return "Revolut"
        }
    }

    /// The only host a link for this provider can have.
    var domain: String {
        switch self {
        case .monzo: return "monzo.me"
        case .paypal: return "paypal.me"
        case .revolut: return "revolut.me"
        }
    }

    /// The handle rule, as the server's CHECK (`20261107170000_balances.sql`) writes it.
    var rule: String {
        switch self {
        case .monzo: return "^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$"
        case .paypal: return "^[a-z0-9]{1,20}$"
        case .revolut: return "^[a-z0-9]{3,32}$"
        }
    }

    /// Whether `handle` follows the rule (lowercase ASCII only).
    func isValid(_ handle: String) -> Bool {
        guard !handle.isEmpty, handle.utf8.allSatisfy({ $0 < 0x80 }), let regex = try? Regex(rule) else { return false }
        return (try? regex.wholeMatch(in: handle)) != nil
    }

    /// Whether a link to pay an amount in `currency` is offered: Monzo only for pounds.
    func isOffered(currency: String) -> Bool { self != .monzo || currency == "GBP" }

    /// Whether the link carries the amount (Revolut's doesn't: "Copy Amount").
    var carriesAmount: Bool { self != .revolut }
}

nonisolated enum PaymentLinks {
    /// What a typed or pasted handle becomes.
    nonisolated enum Normalised: Hashable, Sendable {
        /// Nothing typed: clear the handle (send `null`).
        case cleared
        case handle(String)
        /// Not this provider's handle: show the rule, send nothing.
        case invalid
    }

    /// The handle in `input` (§2.11): trimmed, lowercased, without a scheme, `www.`, the provider's own
    /// address, leading `@`s or anything after `/`, `?` or `#`; another site's address is invalid.
    static func normalise(_ provider: PaymentProvider, _ input: String) -> Normalised {
        var text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return .cleared }
        text = text.lowercased()
        for scheme in ["https://", "http://"] where text.hasPrefix(scheme) {
            text.removeFirst(scheme.count)
            break
        }
        if text.hasPrefix("www.") { text.removeFirst(4) }
        let addresses = [provider.domain + "/"] + (provider == .paypal ? ["paypal.com/paypalme/"] : [])
        if let address = addresses.first(where: { text.hasPrefix($0) }) {
            text.removeFirst(address.count)
        } else if let slash = text.firstIndex(of: "/"), text[..<slash].contains(".") {
            return .invalid
        }
        while text.hasPrefix("@") { text.removeFirst() }
        if let end = text.firstIndex(where: { $0 == "/" || $0 == "?" || $0 == "#" }) { text = String(text[..<end]) }
        return provider.isValid(text) ? .handle(text) : .invalid
    }

    /// `minor` as ASCII digits with "." before the ISO exponent's digits, no grouping and never the
    /// locale's marks: "23.40", "1500", "12.345", "0.05".
    static func amountText(_ minor: Int64, code: String) -> String {
        let exponent = MinorUnits.exponent(code)
        let sign = minor < 0 ? "-" : ""
        let magnitude = minor.magnitude
        guard exponent > 0 else { return sign + String(magnitude) }
        let unit = (0..<exponent).reduce(UInt64(1)) { value, _ in value * 10 }
        let fraction = String(magnitude % unit)
        return sign + String(magnitude / unit) + "." + String(repeating: "0", count: exponent - fraction.count) + fraction
    }

    /// The link to pay `amountMinor` of `currency` to `handle`: `https://monzo.me/<h>/<amount>` (GBP only),
    /// `https://paypal.me/<h>/<amount><CODE>`, `https://revolut.me/<h>` (no amount). Nil for a handle that
    /// breaks the rule, an amount below 1 where the link carries one, or a currency it isn't offered in.
    static func url(_ provider: PaymentProvider, handle: String, amountMinor: Int64, currency: String) -> URL? {
        guard provider.isValid(handle), provider.isOffered(currency: currency) else { return nil }
        let prefix = "https://" + provider.domain + "/"
        switch provider {
        case .monzo:
            guard amountMinor >= 1 else { return nil }
            return URL(string: prefix + handle + "/" + amountText(amountMinor, code: currency))
        case .paypal:
            guard amountMinor >= 1, currency.utf8.count == 3, currency.utf8.allSatisfy({ (65...90).contains($0) }) else {
                return nil
            }
            return URL(string: prefix + handle + "/" + amountText(amountMinor, code: currency) + currency)
        case .revolut:
            return URL(string: prefix + handle)
        }
    }

    /// The provider's domain, as the confirmation names it ("Open monzo.me?").
    static func domain(_ provider: PaymentProvider) -> String { provider.domain }
}
