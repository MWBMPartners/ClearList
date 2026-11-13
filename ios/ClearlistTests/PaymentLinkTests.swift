//
//  PaymentLinkTests.swift
//  ClearlistTests
//
//  Payment links (holiday plan M8, docs/plans/designs/M8-balances.md §2.11, §11.2): handles normalised
//  from what's typed or pasted, links built only to the three providers' hosts, from BalanceVectors.json's
//  `paymentLinks`.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct PaymentLinkTests {
    private let file = BalanceVectors.shared

    private func provider(_ raw: String) throws -> PaymentProvider { try #require(PaymentProvider(rawValue: raw)) }

    private func expected(_ handle: String?) -> PaymentLinks.Normalised {
        switch handle {
        case nil: return .cleared
        case "invalid": return .invalid
        case let handle?: return .handle(handle)
        }
    }

    @Test func handlesNormaliseAndValidatePerProvider() throws {
        for vector in file.paymentLinks.normalise {
            #expect(PaymentLinks.normalise(try provider(vector.provider), vector.input) == expected(vector.handle),
                    "\(vector.provider) \(vector.input)")
        }
        #expect(PaymentProvider.allCases.map(\.rawValue) == ["monzo", "paypal", "revolut"])
        #expect(PaymentProvider.allCases.map(\.domain) == ["monzo.me", "paypal.me", "revolut.me"])
        #expect(PaymentProvider.allCases.map(\.rule)
            == ["^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$", "^[a-z0-9]{1,20}$", "^[a-z0-9]{3,32}$"])
        let cases: [(PaymentProvider, String, PaymentLinks.Normalised)] = [
            (.monzo, "www.monzo.me/sam", .handle("sam")),
            (.monzo, "HTTP://MONZO.ME/Sam", .handle("sam")),
            (.monzo, "http://www.monzo.me/@@sam#pay", .handle("sam")),
            (.monzo, "\n sam \t", .handle("sam")),
            (.monzo, "   ", .cleared),
            (.monzo, "monzo.me", .invalid),
            (.monzo, "@", .invalid),
            (.monzo, "sam-", .invalid),
            (.monzo, "sa", .handle("sa")),
            (.monzo, String(repeating: "a", count: 40), .handle(String(repeating: "a", count: 40))),
            (.monzo, String(repeating: "a", count: 41), .invalid),
            (.monzo, "paypal.me/sam", .invalid),
            (.monzo, "sam/extra", .handle("sam")),
            (.monzo, "sam?x=1", .handle("sam")),
            // Another site's address, even with a ? or # before its dot, is refused before anything is cut.
            (.monzo, "sam#evil.example/x", .invalid),
            (.paypal, "a?.b/sam", .invalid),
            (.paypal, "paypal.me/johnsmith?locale.x=en_GB", .handle("johnsmith")),
            (.paypal, "paypal.com/paypalme/johnsmith", .handle("johnsmith")),
            (.paypal, "john-smith", .invalid),
            (.paypal, "monzo.me/johnsmith", .invalid),
            (.paypal, String(repeating: "a", count: 20), .handle(String(repeating: "a", count: 20))),
            (.revolut, "revolut.me/sam123", .handle("sam123")),
            (.revolut, "sam", .handle("sam")),
            (.revolut, String(repeating: "a", count: 33), .invalid),
            (.revolut, "s\u{301}am", .invalid),
        ]
        for (provider, input, normalised) in cases {
            #expect(PaymentLinks.normalise(provider, input) == normalised, "\(provider) \(input)")
        }
        // Every handle normalise returns is one the rule (and the server's CHECK) accepts.
        for (provider, input, _) in cases {
            if case let .handle(handle) = PaymentLinks.normalise(provider, input) { #expect(provider.isValid(handle)) }
        }
        #expect(!PaymentProvider.monzo.isValid("Sam"))
        #expect(!PaymentProvider.revolut.isValid("sám"))
        #expect(!PaymentProvider.paypal.isValid(""))
        #expect(!PaymentProvider.paypal.isValid("sam\n"))
    }

    @Test func urlsCarryTheAmountWhereSupported() throws {
        for vector in file.paymentLinks.urls {
            let url = PaymentLinks.url(try provider(vector.provider), handle: vector.handle, amountMinor: vector.amount,
                                       currency: vector.currency)
            #expect(url?.absoluteString == vector.url, "\(vector.provider) \(vector.amount) \(vector.currency)")
        }
        #expect(PaymentProvider.allCases.map(\.carriesAmount) == [true, true, false])
        #expect(PaymentProvider.allCases.map(\.name) == ["Monzo", "PayPal", "Revolut"])
        // Nothing to pay, a handle that breaks the rule, or a currency that isn't a code: no link.
        #expect(PaymentLinks.url(.monzo, handle: "sam", amountMinor: 0, currency: "GBP") == nil)
        #expect(PaymentLinks.url(.paypal, handle: "johnsmith", amountMinor: -5, currency: "GBP") == nil)
        #expect(PaymentLinks.url(.paypal, handle: "johnsmith", amountMinor: 100, currency: "gbp") == nil)
        #expect(PaymentLinks.url(.paypal, handle: "johnsmith", amountMinor: 100, currency: "GB/") == nil)
        #expect(PaymentLinks.url(.monzo, handle: "Sam", amountMinor: 100, currency: "GBP") == nil)
        // Revolut links never carry the amount.
        #expect(PaymentLinks.url(.revolut, handle: "sam123", amountMinor: 0, currency: "EUR")?.absoluteString == "https://revolut.me/sam123")
        #expect(PaymentLinks.domain(.paypal) == "paypal.me")
    }

    @Test func onlyAllowedHostsAreEverBuilt() throws {
        let hosts: Set<String> = ["monzo.me", "paypal.me", "revolut.me"]
        var handles = Set(file.paymentLinks.urls.map(\.handle) + file.paymentLinks.normalise.map(\.input)
            + file.paymentLinks.normalise.compactMap(\.handle))
        handles.formUnion(["evil.example", "sam@evil.example", "sam/../x", "sam?x=1", "%2F", "sam#x", "//evil.example", "sam:80",
                           "a.b", "", "@sam", "sam\u{0}", "..", "sam\\evil"])
        var built = 0
        for provider in PaymentProvider.allCases {
            for handle in handles {
                for (amount, currency) in [(Int64(2340), "GBP"), (1500, "JPY"), (12_345, "KWD"), (1, "EUR"), (1_000_000_000, "USD")] {
                    guard let url = PaymentLinks.url(provider, handle: handle, amountMinor: amount, currency: currency) else { continue }
                    built += 1
                    let parts = try #require(URLComponents(url: url, resolvingAgainstBaseURL: false))
                    #expect(parts.scheme == "https")
                    #expect(parts.host.map(hosts.contains) == true, "\(url)")
                    #expect(parts.host == provider.domain)
                    #expect(parts.user == nil && parts.password == nil && parts.port == nil && parts.query == nil && parts.fragment == nil)
                    #expect(parts.path.hasPrefix("/" + handle), "\(url)")
                    #expect(provider.isValid(handle))
                }
            }
        }
        #expect(built > 0)
    }

    @Test func monzoOnlyForPounds() {
        #expect(PaymentProvider.monzo.isOffered(currency: "GBP"))
        for code in ["EUR", "USD", "JPY", "gbp"] {
            #expect(!PaymentProvider.monzo.isOffered(currency: code))
            #expect(PaymentLinks.url(.monzo, handle: "sam", amountMinor: 2340, currency: code) == nil)
        }
        for provider in [PaymentProvider.paypal, .revolut] {
            #expect(["GBP", "EUR", "USD", "JPY"].allSatisfy(provider.isOffered))
        }
        #expect(PaymentLinks.url(.monzo, handle: "sam", amountMinor: 2340, currency: "GBP")?.absoluteString == "https://monzo.me/sam/23.40")
    }

    @Test func amountTextIgnoresTheLocale() {
        for vector in file.paymentLinks.amountText {
            #expect(PaymentLinks.amountText(vector.amount, code: vector.currency) == vector.text, "\(vector.amount) \(vector.currency)")
        }
        #expect(PaymentLinks.amountText(1_000_000_000, code: "GBP") == "10000000.00")
        #expect(PaymentLinks.amountText(12_345, code: "CLF") == "1.2345")
        #expect(PaymentLinks.amountText(0, code: "GBP") == "0.00")
        #expect(PaymentLinks.amountText(-5, code: "GBP") == "-0.05")
        // What a German or French phone would show, and what the link carries.
        #expect(MinorUnits.text(123_456, code: "EUR", locale: Locale(identifier: "de_DE")).contains("1.234,56"))
        #expect(PaymentLinks.amountText(123_456, code: "EUR") == "1234.56")
        #expect(PaymentLinks.amountText(123_456, code: "EUR").allSatisfy { $0.isASCII && ($0.isNumber || $0 == ".") })
    }
}
