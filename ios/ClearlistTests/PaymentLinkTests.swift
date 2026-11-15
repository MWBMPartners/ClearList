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

// MARK: - The service (T6): `PaymentLinksService` (§5.1, §5.2, API_CONTRACT §1.8)

private let samLinks = "00000000-0000-4000-8000-00000000005a"
private let alexLinks = "00000000-0000-4000-8000-0000000000a1"
private func linksID(_ id: UUID) -> String { id.uuidString.lowercased() }
private func linksStub(_ status: Int, _ json: Any) -> (Data, URLResponse) {
    ((try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8),
     HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
}

extension PaymentLinkTests {
    @Test func coMembersLinksAreCachedPerListAndForgottenOnSignOut() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasBalances = true
        await device.start()
        let clock = device.clock
        let links = PaymentLinksService(supabase: device.manager, balancesAvailable: { device.bills.balancesAvailable }, now: { clock.now })
        let list = UUID(), other = UUID()
        device.server.paymentLinkRows = [
            ["user_id": samLinks.uppercased(), "monzo": "sam-smith", "paypal": NSNull(), "revolut": "sam123"],
            ["user_id": alexLinks, "monzo": "Not a handle!", "paypal": NSNull(), "revolut": NSNull()],   // never a link from a bad handle
            ["user_id": device.me, "monzo": NSNull(), "paypal": "me1", "revolut": NSNull()],
        ]
        let calls = { device.server.log.filter { $0.path == "/rest/v1/rpc/clearlist_payment_links" } }
        let read = await links.links(listID: list)
        #expect(read?[samLinks] == PaymentHandles(monzo: "sam-smith", revolut: "sam123") && read?[alexLinks] == nil)
        #expect(read?[device.me]?.paypal == "me1" && read?[samLinks]?.providers == [.monzo, .revolut])
        #expect(calls().count == 1 && (calls()[0].body as? NSDictionary) == ["p_list": linksID(list)] && calls()[0].method == "POST")
        // In memory, per list, for 10 minutes.
        _ = await links.links(listID: list)
        #expect(calls().count == 1)
        _ = await links.links(listID: other)
        #expect(calls().count == 2)
        clock.now = clock.now.addingTimeInterval(599)
        _ = await links.links(listID: list)
        #expect(calls().count == 2)
        clock.now = clock.now.addingTimeInterval(1)
        _ = await links.links(listID: list)
        _ = await links.links(listID: other)
        #expect(calls().count == 4, "Both read again once ten minutes have passed")
        // Forgotten for a list the user is no longer on, and on sign-out or an account switch.
        links.forget(listIDs: [list])
        #expect(links.cachedLinks(listID: list) == nil && links.cachedLinks(listID: other) != nil)
        links.resetForAccountTransition()
        #expect(links.cachedLinks(listID: other) == nil)
        // Off the list (403 42501): none for that list.
        device.server.role = "revoked"
        let refused = await links.links(listID: list)
        #expect(refused == nil && links.cachedLinks(listID: list)?.isEmpty == true)
        // The network: none, and asked again next time.
        device.server.role = "owner"
        device.server.offline = true
        let offline = await links.links(listID: other)
        #expect(offline == nil && links.cachedLinks(listID: other) == nil)
        device.server.offline = false
        // A server without the RPC (404 PGRST202): none for the session.
        device.server.missingRPCs = ["clearlist_payment_links"]
        let missing = await links.links(listID: other)
        #expect(missing == nil && links.isAvailable == false)
        device.server.missingRPCs = []
        let count = calls().count
        _ = await links.links(listID: UUID())
        #expect(calls().count == count, "Not asked again this session")
    }

    @Test func ownLinksPatchOnlyTheSignedInRow() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasBalances = true
        await device.start()
        let links = PaymentLinksService(supabase: device.manager, balancesAvailable: { true })
        device.server.clearLog()
        await links.loadMine()
        #expect(links.mineState == .loaded && links.mine.isEmpty)
        let get = try #require(device.server.log.first { $0.path == "/rest/v1/clearlist_profiles" })
        #expect(get.method == "GET" && get.query == "id=eq.\(device.me)&select=pay_monzo,pay_paypal,pay_revolut")
        // A pasted link is reduced to the handle; one provider per request, the signed-in row only.
        device.server.clearLog()
        #expect(await links.set(.monzo, handle: " https://monzo.me/Sam-Smith/23.40 ") == .saved)
        let patch = try #require(device.server.writes.first)
        #expect(patch.method == "PATCH" && patch.path == "/rest/v1/clearlist_profiles" && patch.query == "id=eq.\(device.me)")
        #expect(patch.prefer == "return=representation" && (patch.body as? NSDictionary) == ["pay_monzo": "sam-smith"])
        #expect(links.mine.monzo == "sam-smith" && device.server.profile["pay_monzo"] as? String == "sam-smith")
        // Not a handle: nothing is sent.
        device.server.clearLog()
        #expect(await links.set(.paypal, handle: "not a handle!") == .invalid && device.server.writes.isEmpty)
        #expect(await links.set(.revolut, handle: "https://example.com/sam123") == .invalid && device.server.writes.isEmpty)
        // Cleared: an explicit null.
        #expect(await links.set(.monzo, handle: "   ") == .saved)
        #expect((device.server.writes.first?.body as? [String: Any])?["pay_monzo"] is NSNull && links.mine.monzo == nil)
        // A CHECK refusing it, or no row matched: "Couldn't save your payment link. Try again."
        device.server.intercept = { request in
            guard request.httpMethod == "PATCH" else { return nil }
            return linksStub(400, ["code": "23514", "message": "violates check constraint \"clearlist_profiles_pay_paypal_format\""])
        }
        #expect(await links.set(.paypal, handle: "sam1") == .failed)
        device.server.intercept = { request in request.httpMethod == "PATCH" ? linksStub(200, [[String: Any]]()) : nil }
        #expect(await links.set(.paypal, handle: "sam1") == .failed)
        device.server.intercept = nil
        // The server's own-row policy: another user's row is never changed (nothing matches).
        let reply = try await device.manager.billRequest(path: "/rest/v1/clearlist_profiles?id=eq.\(samLinks)", method: "PATCH",
                                                         body: ["pay_monzo": "sam-smith"], prefer: "return=representation")
        #expect(BillWire.rows(reply.data).isEmpty)
        // A server without the M8 migration: "Payment links aren't available yet."
        let old = BillDevice()
        defer { old.remove() }
        await old.start()
        let oldLinks = PaymentLinksService(supabase: old.manager, balancesAvailable: { false })
        await oldLinks.loadMine()
        #expect(oldLinks.mineState == .unavailable)
        #expect(await oldLinks.set(.monzo, handle: "sam-smith") == .unavailable)
    }
}

// MARK: - Settings ▸ Payments (TB1 IOS-T05): the rule under the field, and what saving sends

extension PaymentLinkTests {
    /// The rule each field shows (`PaymentLinksSection.rule`) says what the provider takes: the lengths at its edges, and
    /// hyphens only for Monzo (never at either end). A handle outside them is refused before anything is sent, so a
    /// mistyped handle never becomes someone else's.
    @Test func paymentHandleRuleSaysWhatEachProviderTakes() {
        #expect(PaymentLinksSection.rule(.monzo) == "Use 2 to 40 letters, numbers or hyphens.")
        #expect(PaymentLinksSection.rule(.paypal) == "Use up to 20 letters or numbers.")
        #expect(PaymentLinksSection.rule(.revolut) == "Use 3 to 32 letters or numbers.")
        let rules: [(PaymentProvider, ClosedRange<Int>, hyphens: Bool)] = [(.monzo, 2...40, true), (.paypal, 1...20, false),
                                                                            (.revolut, 3...32, false)]
        for (provider, lengths, hyphens) in rules {
            for length in [lengths.lowerBound - 1, lengths.lowerBound, lengths.upperBound, lengths.upperBound + 1] where length > 0 {
                let handle = String(repeating: "a", count: length)
                #expect(provider.isValid(handle) == lengths.contains(length), "\(provider) \(length)")
                let expected: PaymentLinks.Normalised = lengths.contains(length) ? .handle(handle) : .invalid
                #expect(PaymentLinks.normalise(provider, handle) == expected,
                        "\(provider) \(length)")
            }
            #expect(provider.isValid("a1b2c3"), "\(provider): letters and numbers")
            #expect(provider.isValid("ab-cd") == hyphens, "\(provider): a hyphen inside")
            for handle in ["-abc", "abc-", "ab_cd", "ab.cd", "ab cd", "abç"] { #expect(!provider.isValid(handle), "\(provider) \(handle)") }
        }
    }

    /// Saving (`PaymentLinksService.set`, what the field's commit calls): trimmed, lowercased and cut to the handle, at
    /// each provider's shortest; anything the rule refuses is `.invalid` with nothing sent and nothing changed.
    @Test func paymentHandleTrimsAndRejectsInvalid() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasBalances = true
        await device.start()
        let links = PaymentLinksService(supabase: device.manager, balancesAvailable: { true })
        await links.loadMine()
        #expect(links.mineState == .loaded && links.mine.isEmpty)
        device.server.clearLog()
        let refused: [(PaymentProvider, String)] = [(.monzo, "a"), (.monzo, "-sam"), (.monzo, String(repeating: "a", count: 41)),
                                                    (.paypal, "sam-smith"), (.paypal, String(repeating: "a", count: 21)),
                                                    (.revolut, "ab"), (.revolut, " https://revolut.me/ab "), (.revolut, "monzo.me/sam123")]
        for (provider, typed) in refused {
            #expect(await links.set(provider, handle: typed) == .invalid, "\(provider) \(typed)")
        }
        #expect(device.server.writes.isEmpty && links.mine.isEmpty)
        let saved: [(PaymentProvider, String, String)] = [(.monzo, "  @SA ", "sa"), (.paypal, "\thttps://www.PayPal.me/A?x=1\n", "a"),
                                                          (.revolut, "Revolut.me/ABC", "abc")]
        for (provider, typed, handle) in saved {
            device.server.clearLog()
            #expect(await links.set(provider, handle: typed) == .saved, "\(provider) \(typed)")
            #expect(device.server.writes.count == 1)
            #expect((device.server.writes.first?.body as? NSDictionary) == ["pay_\(provider.rawValue)": handle])
            #expect(links.mine[provider] == handle && device.server.profile["pay_\(provider.rawValue)"] as? String == handle)
        }
        #expect(links.mine == PaymentHandles(monzo: "sa", paypal: "a", revolut: "abc"))
    }
}
