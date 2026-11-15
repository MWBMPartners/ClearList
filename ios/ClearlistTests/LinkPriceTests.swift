//
//  LinkPriceTests.swift
//  ClearlistTests
//
//  The link price check (holiday plan M9e, docs/plans/designs/M9e-link-price-check.md §11.2): the baseline's key,
//  bounds and staleness, when one is saved, what a check shows against it, copies, and Check Price Now itself over
//  `LinkPreviews` with a stubbed fetch and a controllable clock. No network. Android ports these under the same
//  names, as sentences (`LinkPriceCheckTest`, `LinkPreviewsTest`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// The design's link L.
private let johnLewis = "https://www.johnlewis.com/le-creuset-casserole/p123"
private let mug = "https://example.com/mug"
private let toaster = "https://example.com/toaster"
private let kettle = "https://example.com/kettle"
/// 2026-10-03T09:41:00Z.
private let addedAt = Date(timeIntervalSince1970: 1_791_020_460)
/// The design's baseline B: GBP 239.00 on L, read at `addedAt`.
private let baselineB = LinkPriceBaseline(amountMinor: 23900, currency: "GBP", at: addedAt, key: "427696a74965f92b")

private func gbp(_ minor: Int64) -> LinkPreview.Price { .init(amountMinor: minor, currency: "GBP") }
private func casserole(_ price: LinkPreview.Price?) -> LinkPreview {
    LinkPreview(title: "Le Creuset Casserole", imageURL: "https://media.example.com/p/123.jpg", price: price)
}

/// A controllable clock and a recording fetch (as `LinkPreviewTests`' stub).
@MainActor
private final class PriceStub {
    var now = Date(timeIntervalSince1970: 1_793_000_000)
    var outcomes: [LinkPreviewOutcome] = []
    var fallback: LinkPreviewOutcome = .preview(casserole(gbp(23900)))
    /// While set, every fetch waits for `release()`.
    var holds = false
    private var held: [CheckedContinuation<Void, Never>] = []
    private(set) var fetched: [String] = []
    var signedIn = true

    var isHolding: Bool { !held.isEmpty }

    func previews(directory: URL? = nil) -> LinkPreviews {
        LinkPreviews(fetch: { [self] link in
            fetched.append(link)
            let outcome = outcomes.isEmpty ? fallback : outcomes.removeFirst()
            if holds { await withCheckedContinuation { held.append($0) } }
            return outcome
        }, isSignedIn: { [self] in signedIn }, directory: directory, now: { [self] in now })
    }

    func release() {
        holds = false
        for fetch in held { fetch.resume() }
        held.removeAll()
    }

    /// Waits (bounded) until `condition` holds.
    func until(_ condition: () -> Bool) async {
        for _ in 0..<5_000 where !condition() { try? await Task.sleep(nanoseconds: 1_000_000) }
    }
}

private func temporaryDirectory() throws -> URL {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent("link-prices-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    return url
}

@MainActor
@Suite struct LinkPriceTests {

    // MARK: Model and rules (§2, §4.3)

    @Test func baselineKeyIsTheLinksHashPrefix() {
        // The same three vectors as the backend test (list-item-link-price.test.mjs) and Android.
        #expect(LinkPriceBaseline.key(johnLewis) == "427696a74965f92b")
        #expect(LinkPriceBaseline.key("https://shop.example/p/1?colour=red") == "895027d47b2066f6")
        #expect(LinkPriceBaseline.key("https://example.com/") == "0f115db062b7c0dd")
        #expect(ServerBounds.linkPriceKeyLength == 16)
        for link in [johnLewis, "https://example.com/", "https://www.example.com/kettle"] {
            let key = LinkPriceBaseline.key(link)
            #expect(key.count == 16)
            // The preview cache's file name cut short, so the server's CHECK takes it.
            #expect(LinkPreviewCache.key(link).hasPrefix(key))
            #expect(ServerBounds.linkPrice(minor: 1, currency: "GBP", at: addedAt, key: key) != nil)
        }
        // The link as stored, never normalised again: another spelling is another key.
        #expect(LinkPriceBaseline.key("https://Example.com/") != LinkPriceBaseline.key("https://example.com/"))
        #expect(LinkPriceBaseline.from(gbp(23900), link: johnLewis, fetchedAt: addedAt) == baselineB)
        #expect(LinkPriceBaseline.from(nil, link: johnLewis, fetchedAt: addedAt) == nil)
    }

    @Test func priceComparisonVectors() {
        let example = "https://example.com/"
        let rows: [(LinkPriceBaseline?, String?, LinkPreview.Price?, LinkPriceCheck.Comparison)] = [
            (baselineB, johnLewis, gbp(19900), .lower(by: 4000, was: baselineB)),
            (baselineB, johnLewis, gbp(25100), .higher(by: 1200, was: baselineB)),
            (baselineB, johnLewis, gbp(23900), .same(was: baselineB)),
            (nil, johnLewis, gbp(19900), .firstPrice),
            (baselineB, example, gbp(19900), .firstPrice),                    // a stale key
            (baselineB, johnLewis, .init(amountMinor: 22900, currency: "EUR"), .otherCurrency(was: baselineB)),
            (baselineB, johnLewis, nil, .noPrice(was: baselineB)),
            (nil, johnLewis, nil, .noPrice(was: nil)),
            (baselineB, nil, gbp(19900), .firstPrice),                        // no link applies
        ]
        for (baseline, link, current, expected) in rows {
            #expect(LinkPriceCheck.compare(baseline: baseline, link: link, current: current) == expected,
                    "\(String(describing: baseline?.amountMinor)) \(link ?? "nil") \(String(describing: current))")
        }
        // A difference of one minor unit is a difference; the extremes don't overflow.
        #expect(LinkPriceCheck.compare(baseline: baselineB, link: johnLewis, current: gbp(23899)) == .lower(by: 1, was: baselineB))
        #expect(LinkPriceCheck.compare(baseline: baselineB, link: johnLewis, current: gbp(23901)) == .higher(by: 1, was: baselineB))
        let top = LinkPriceBaseline(amountMinor: LinkPreview.maxAmountMinor, currency: "GBP", at: addedAt, key: baselineB.key)
        #expect(LinkPriceCheck.compare(baseline: top, link: johnLewis, current: gbp(1)) == .lower(by: LinkPreview.maxAmountMinor - 1, was: top))
        // Two items with the link share one check; each compares it with its own baseline.
        #expect(LinkPriceCheck.compare(baseline: nil, link: johnLewis, current: gbp(19900)) == .firstPrice)
    }

    @Test func aStaleBaselineForAnotherLinkIsIgnored() {
        let other = "https://www.johnlewis.com/le-creuset-casserole/p124"
        #expect(baselineB.applies(to: johnLewis))
        #expect(!baselineB.applies(to: other))
        #expect(!baselineB.applies(to: nil))
        // An older app changed the link and left the four columns behind: the item reads a baseline, which applies
        // to no link it has.
        let item = ListItem(name: "Casserole")
        item.link = johnLewis
        item.linkPriceBaseline = baselineB
        item.link = other
        #expect(item.linkPriceBaseline == baselineB)
        #expect(item.linkPriceBaseline?.applies(to: item.link) == false)
        // Ignored everywhere: a check compares it as none…
        #expect(LinkPriceCheck.compare(baseline: item.linkPriceBaseline, link: item.link, current: gbp(19900)) == .firstPrice)
        #expect(LinkPriceCheck.compare(baseline: item.linkPriceBaseline, link: item.link, current: nil) == .noPrice(was: nil))
        // …and the next write replaces it.
        let replaced = LinkPriceRules.toSave(price: gbp(19900), link: other, fetchedAt: addedAt, now: addedAt,
                                             existing: item.linkPriceBaseline, itemLink: item.link, isEditable: true)
        #expect(replaced == LinkPriceBaseline(amountMinor: 19900, currency: "GBP", at: addedAt, key: LinkPriceBaseline.key(other)))
        #expect(replaced?.applies(to: other) == true)
        // A link `fitServerBounds` drops leaves it stale, harmlessly: without a link it can't apply.
        item.link = "https://example.com/a b"
        item.fitServerBounds()
        #expect(item.link == nil && item.linkPriceBaseline == baselineB && item.linkPriceBaseline?.applies(to: item.link) == false)
    }

    @Test func boundsTakeAllFourOrNone() {
        let key = baselineB.key
        #expect(ServerBounds.linkPrice(minor: 23900, currency: "GBP", at: addedAt, key: key) == baselineB)
        // Never part of one.
        #expect(ServerBounds.linkPrice(minor: nil, currency: "GBP", at: addedAt, key: key) == nil)
        #expect(ServerBounds.linkPrice(minor: 23900, currency: nil, at: addedAt, key: key) == nil)
        #expect(ServerBounds.linkPrice(minor: 23900, currency: "GBP", at: nil, key: key) == nil)
        #expect(ServerBounds.linkPrice(minor: 23900, currency: "GBP", at: addedAt, key: nil) == nil)
        // The amount: 1…9 999 999 999 (the preview's bound and the server's CHECK).
        for minor: Int64 in [1, 9_999_999_999] {
            #expect(ServerBounds.linkPrice(minor: minor, currency: "GBP", at: addedAt, key: key)?.amountMinor == minor)
        }
        for minor: Int64 in [0, -1, 10_000_000_000, .max, .min] {
            #expect(ServerBounds.linkPrice(minor: minor, currency: "GBP", at: addedAt, key: key) == nil, "\(minor)")
        }
        // The currency: exactly three ASCII capitals, never uppercased.
        #expect(ServerBounds.linkPrice(minor: 1500, currency: "JPY", at: addedAt, key: key)?.currency == "JPY")
        for currency in ["gbp", "Gbp", "GB", "GBPP", "G1P", "ÄBC", "", " GB"] {
            #expect(ServerBounds.linkPrice(minor: 1, currency: currency, at: addedAt, key: key) == nil, "\(currency)")
        }
        // The time: a real instant from 1970 to 9999, kept in whole seconds; never clamped.
        let cut = ServerBounds.linkPrice(minor: 1, currency: "GBP", at: addedAt.addingTimeInterval(0.75), key: key)
        #expect(cut?.at == addedAt)
        #expect(ServerBounds.linkPrice(minor: 1, currency: "GBP", at: Date(timeIntervalSince1970: 0), key: key) != nil)
        let last = Date(timeIntervalSince1970: TimeInterval(ServerBounds.latestEpochSecond))
        #expect(ServerBounds.linkPrice(minor: 1, currency: "GBP", at: last, key: key)?.at == last)
        for seconds in [-1, Double(ServerBounds.latestEpochSecond + 1), .nan, .infinity, -.infinity] {
            #expect(ServerBounds.linkPrice(minor: 1, currency: "GBP", at: Date(timeIntervalSince1970: seconds), key: key) == nil,
                    "\(seconds)")
        }
        // The key: exactly 16 of 0-9a-f.
        for bad in [String(key.dropLast()), key + "0", key.uppercased(), "427696a74965f92g", String(repeating: " ", count: 16), ""] {
            #expect(ServerBounds.linkPrice(minor: 1, currency: "GBP", at: addedAt, key: bad) == nil, "\(bad)")
        }
        // Idempotent.
        #expect(cut.flatMap { LinkPriceBaseline.bounded(minor: $0.amountMinor, currency: $0.currency, at: $0.at, key: $0.key) } == cut)

        // The item writes all four or none, and reads only a whole one.
        let item = ListItem(name: "Casserole")
        item.link = johnLewis
        #expect(item.linkPriceBaseline == nil)
        item.linkPriceBaseline = baselineB
        #expect(item.linkPriceMinor == 23900 && item.linkPriceCurrency == "GBP" && item.linkPriceAt == addedAt
                && item.linkPriceKey == key)
        #expect(item.linkPriceBaseline == baselineB)
        item.linkPriceBaseline = nil
        #expect(item.linkPriceMinor == nil && item.linkPriceCurrency == nil && item.linkPriceAt == nil && item.linkPriceKey == nil)
        // Part of one (a bad copy, a corrupt store) reads as none, syncs as none, and is cleared where items are written.
        item.linkPriceMinor = 23900
        item.linkPriceCurrency = "GBP"
        #expect(item.linkPriceBaseline == nil)
        let fields = SyncedItemFields(item)
        #expect(fields.linkPriceMinor == nil && fields.linkPriceCurrency == nil && fields.linkPriceAt == nil
                && fields.linkPriceKey == nil)
        item.fitServerBounds()
        #expect(item.linkPriceMinor == nil && item.linkPriceCurrency == nil)
        // A whole one is kept, cut to whole seconds.
        item.linkPriceMinor = 23900
        item.linkPriceCurrency = "GBP"
        item.linkPriceAt = addedAt.addingTimeInterval(0.5)
        item.linkPriceKey = key
        item.fitServerBounds()
        #expect(item.linkPriceBaseline == baselineB && item.linkPriceAt == addedAt)
        #expect(SyncedItemFields(item).linkPriceAt == 1_791_020_460)
    }

    @Test func onlyAFreshPreviewSavesABaseline() {
        let now = addedAt.addingTimeInterval(60)
        func save(price: LinkPreview.Price? = gbp(23900), link: String = johnLewis, fetchedAt: Date? = addedAt,
                  existing: LinkPriceBaseline? = nil, itemLink: String? = johnLewis, isEditable: Bool = true) -> LinkPriceBaseline? {
            LinkPriceRules.toSave(price: price, link: link, fetchedAt: fetchedAt, now: now, existing: existing,
                                  itemLink: itemLink, isEditable: isEditable)
        }
        // A fresh preview with a price, on an editable item whose link is still that link, with no baseline.
        #expect(save() == baselineB)
        // Read at the fetch, in whole seconds.
        #expect(save(fetchedAt: addedAt.addingTimeInterval(0.4)) == baselineB)
        // Fetched within the cache's 7 days: saved; at 7 days or older (a months-old cache entry): not.
        let week = LinkPreviewCache.freshFor
        #expect(week == 7 * 24 * 60 * 60)
        #expect(save(fetchedAt: now.addingTimeInterval(-week + 1))?.at == now.addingTimeInterval(-week + 1))
        #expect(save(fetchedAt: now.addingTimeInterval(-week)) == nil)
        #expect(save(fetchedAt: now.addingTimeInterval(-8 * 24 * 60 * 60)) == nil)
        #expect(save(fetchedAt: nil) == nil)
        // No price, a viewer's or read-only item, or the link changed (or removed) meanwhile: nothing.
        #expect(save(price: nil) == nil)
        #expect(save(isEditable: false) == nil)
        #expect(save(itemLink: "https://example.com/other") == nil)
        #expect(save(itemLink: nil) == nil)
        // A baseline that applies is kept, whatever the page says now; a stale one is replaced.
        let applying = LinkPriceBaseline(amountMinor: 25100, currency: "GBP", at: addedAt, key: baselineB.key)
        #expect(save(existing: applying) == nil)
        #expect(save(price: .init(amountMinor: 22900, currency: "EUR"), existing: applying) == nil)
        let stale = LinkPriceBaseline(amountMinor: 25100, currency: "GBP", at: addedAt, key: LinkPriceBaseline.key(mug))
        #expect(save(existing: stale) == baselineB)
        // Only what the server accepts (a validated preview never has more).
        #expect(save(price: gbp(0)) == nil)
        #expect(save(price: .init(amountMinor: 100, currency: "gbp")) == nil)
    }

    @Test func copiesKeepTheBaselineWithTheLink() throws {
        let container = try ModelContainer(for: ClearList.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let list = ClearList(name: "Wedding gifts", emoji: "🎁", listType: .general)
        list.isPermanent = true
        context.insert(list)
        let gift = ListItem(name: "Casserole", sortOrder: 0)
        gift.link = johnLewis
        gift.linkPriceBaseline = baselineB
        gift.isChecked = true
        gift.list = list
        context.insert(gift)
        let plain = ListItem(name: "Card", sortOrder: 1)
        plain.link = mug
        plain.list = list
        context.insert(plain)
        try context.save()

        let copy = ListTemplates.copy(of: gift)
        #expect(copy.link == johnLewis && copy.linkPriceBaseline == baselineB)
        #expect(copy.linkPriceBaseline?.applies(to: copy.link) == true)
        #expect(ListTemplates.copy(of: plain).linkPriceBaseline == nil)
        // Templates, lists started from them, archives: the same link, so the same key.
        let template = ListTemplates.saveAsTemplate(list, in: context)
        #expect(template.items.first { $0.name == "Casserole" }?.linkPriceBaseline == baselineB)
        let started = ListTemplates.startList(from: template, in: context)
        #expect(started.items.first { $0.name == "Casserole" }?.linkPriceBaseline == baselineB)
        #expect(started.items.first { $0.name == "Card" }?.linkPriceBaseline == nil)
        PermanentListCycle.archiveTripAndClear(list, in: context)
        try context.save()
        let archive = try #require(try context.fetch(FetchDescriptor<ClearList>()).first(where: \.isArchived))
        #expect(archive.items.first { $0.name == "Casserole" }?.linkPriceBaseline == baselineB)
        // A stale one is copied as it is: still stale on the copy.
        gift.link = mug
        #expect(ListTemplates.copy(of: gift).linkPriceBaseline?.applies(to: mug) == false)
        _ = container
    }

    // MARK: Check Price Now (§4.1, §4.2)

    @Test func checkBypassesFreshnessButNotTheRateLimit() async {
        let stub = PriceStub()
        let previews = stub.previews()
        // A fresh preview is answered by loads with no network…
        #expect(await previews.load(johnLewis).value == casserole(gbp(23900)))
        #expect(await previews.load(johnLewis).value == casserole(gbp(23900)))
        #expect(stub.fetched == [johnLewis])
        // …and a check asks the page again.
        stub.outcomes = [.preview(casserole(gbp(19900)))]
        #expect(await previews.check(johnLewis) == .preview(casserole(gbp(19900)), fetchedAt: stub.now))
        #expect(stub.fetched == [johnLewis, johnLewis])
        // The link's own backoffs hold passive loads, not a check: an hour after an unavailable answer…
        stub.outcomes = [.unavailable]
        #expect(await previews.load(mug).value == nil)
        #expect(await previews.load(mug).value == nil)
        #expect(stub.fetched.count == 3)
        #expect(await previews.check(mug) == .preview(casserole(gbp(23900)), fetchedAt: stub.now))
        #expect(stub.fetched.count == 4)
        // …and five minutes after an offline one.
        stub.outcomes = [.offline]
        #expect(await previews.load(toaster).value == nil)
        #expect(await previews.load(toaster).value == nil)
        #expect(stub.fetched.count == 5)
        #expect(await previews.check(toaster) == .preview(casserole(gbp(23900)), fetchedAt: stub.now))
        #expect(stub.fetched.count == 6)

        // The account's rate limit holds every link, checks included, with no request: at least a minute…
        let kettle = "https://example.com/kettle", cup = "https://example.com/cup"
        let limited = stub.now
        stub.outcomes = [.retryAfter(10)]
        #expect(await previews.check(kettle) == .rateLimited(until: limited.addingTimeInterval(60)))
        #expect(stub.fetched.count == 7)
        stub.now += 30
        #expect(await previews.check(kettle) == .rateLimited(until: limited.addingTimeInterval(60)))
        #expect(await previews.check(cup) == .rateLimited(until: limited.addingTimeInterval(60)))
        #expect(await previews.load(cup).value == nil)
        #expect(stub.fetched.count == 7)
        stub.now += 30
        #expect(await previews.check(cup) == .preview(casserole(gbp(23900)), fetchedAt: stub.now))
        #expect(stub.fetched.count == 8)
        // …or the server's longer wait.
        let longer = stub.now
        stub.outcomes = [.retryAfter(600)]
        #expect(await previews.check(kettle) == .rateLimited(until: longer.addingTimeInterval(600)))
        stub.now += 599
        #expect(await previews.check(kettle) == .rateLimited(until: longer.addingTimeInterval(600)))
        #expect(stub.fetched.count == 9)
        stub.now += 1
        #expect(await previews.check(kettle) == .preview(casserole(gbp(23900)), fetchedAt: stub.now))
        #expect(stub.fetched.count == 10)
    }

    @Test func checksCoolDownPerLinkAfterANetworkAnswer() async {
        let stub = PriceStub()
        let previews = stub.previews()
        let first = stub.now
        #expect(await previews.check(johnLewis) == .preview(casserole(gbp(23900)), fetchedAt: first))
        // A minute per link after the page answered: no request, the last result stands.
        stub.now += 59
        #expect(await previews.check(johnLewis) == .coolingDown(until: first.addingTimeInterval(60)))
        #expect(stub.fetched == [johnLewis])
        #expect(previews.lastCheck(johnLewis)?.fetch == .preview(casserole(gbp(23900)), fetchedAt: first))
        #expect(previews.lastCheck(johnLewis)?.isCoolingDown(at: stub.now) == true)
        // Per link: another link is checked at once.
        #expect(await previews.check(mug) == .preview(casserole(gbp(23900)), fetchedAt: stub.now))
        #expect(stub.fetched == [johnLewis, mug])
        // It ends at 60 s.
        stub.now = first.addingTimeInterval(60)
        #expect(previews.lastCheck(johnLewis)?.isCoolingDown(at: stub.now) == false)
        #expect(await previews.check(johnLewis) == .preview(casserole(gbp(23900)), fetchedAt: stub.now))
        #expect(stub.fetched == [johnLewis, mug, johnLewis])
        // An answer without a preview started one too: the page was asked for.
        let unavailable = stub.now
        stub.outcomes = [.unavailable]
        #expect(await previews.check(toaster) == .unavailable)
        stub.now += 30
        #expect(await previews.check(toaster) == .coolingDown(until: unavailable.addingTimeInterval(60)))
        #expect(stub.fetched.count == 4)
        #expect(previews.lastCheck(toaster) == LinkPriceCheckRecord(at: unavailable, fetch: .unavailable, startsCooldown: true))
        #expect(LinkPriceCheckRecord.cooldown == 60)
    }

    @Test func anOfflineCheckCanBeRetriedAtOnce() async {
        let stub = PriceStub()
        let previews = stub.previews()
        stub.outcomes = [.offline]
        #expect(await previews.check(johnLewis) == .offline)
        #expect(previews.lastCheck(johnLewis) == LinkPriceCheckRecord(at: stub.now, fetch: .offline, startsCooldown: false))
        #expect(previews.lastCheck(johnLewis)?.cooldownEnds == nil)
        // No answer reached the page: a tap asks again at once.
        #expect(await previews.check(johnLewis) == .preview(casserole(gbp(23900)), fetchedAt: stub.now))
        #expect(stub.fetched == [johnLewis, johnLewis])
        // Passive loads still wait their five minutes after an offline check.
        stub.outcomes = [.offline]
        #expect(await previews.check(mug) == .offline)
        #expect(await previews.load(mug).value == nil)
        #expect(stub.fetched.count == 3)
        stub.now += 5 * 60
        #expect(await previews.load(mug).value == casserole(gbp(23900)))
        #expect(stub.fetched.count == 4)
        // A rate limit's answer starts no cooldown either: once it ends, a tap asks at once.
        stub.outcomes = [.retryAfter(60)]
        #expect(await previews.check(toaster) == .rateLimited(until: stub.now.addingTimeInterval(60)))
        #expect(previews.lastCheck(toaster)?.startsCooldown == false)
        stub.now += 60
        #expect(await previews.check(toaster) == .preview(casserole(gbp(23900)), fetchedAt: stub.now))
        #expect(stub.fetched.count == 6)
    }

    @Test func aCheckJoinsALoadInFlight() async {
        let stub = PriceStub()
        let previews = stub.previews()
        // A passive load is asking the page when the person taps: the check takes its answer, one request.
        stub.holds = true
        let load = previews.load(johnLewis)
        let check = Task { await previews.check(johnLewis) }
        await stub.until { stub.isHolding && previews.isChecking(johnLewis) }
        #expect(stub.isHolding && previews.isChecking(johnLewis))
        stub.release()
        #expect(await check.value == .preview(casserole(gbp(23900)), fetchedAt: stub.now))
        #expect(await load.value == casserole(gbp(23900)))
        #expect(stub.fetched == [johnLewis])
        #expect(!previews.isChecking(johnLewis))
        #expect(previews.lastCheck(johnLewis)?.startsCooldown == true)

        // A load in flight that brings no preview: the check then asks itself, past the link's new backoff.
        stub.holds = true
        stub.outcomes = [.unavailable]
        let failing = previews.load(mug)
        let retry = Task { await previews.check(mug) }
        await stub.until { stub.isHolding && previews.isChecking(mug) }
        stub.release()
        #expect(await retry.value == .preview(casserole(gbp(23900)), fetchedAt: stub.now))
        #expect(await failing.value == nil)
        #expect(stub.fetched == [johnLewis, mug, mug])

        // Passive loads join a check's request rather than sending their own.
        stub.holds = true
        let checking = Task { await previews.check(toaster) }
        await stub.until { stub.isHolding }
        let joined = previews.load(toaster)
        stub.release()
        #expect(await checking.value == .preview(casserole(gbp(23900)), fetchedAt: stub.now))
        #expect(await joined.value == casserole(gbp(23900)))
        #expect(stub.fetched == [johnLewis, mug, mug, toaster])
    }

    @Test func theLastCheckIsKeptForTheLink() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let stub = PriceStub()
        let previews = stub.previews(directory: directory)
        #expect(previews.lastCheck(johnLewis) == nil)
        let checked = stub.now
        stub.outcomes = [.preview(casserole(gbp(19900)))]
        _ = await previews.check(johnLewis)
        let record = LinkPriceCheckRecord(at: checked, fetch: .preview(casserole(gbp(19900)), fetchedAt: checked),
                                          startsCooldown: true)
        #expect(previews.lastCheck(johnLewis) == record)
        #expect(previews.lastChecks == [johnLewis: record])
        #expect(record.cooldownEnds == checked.addingTimeInterval(60))
        #expect(previews.lastCheck(mug) == nil)
        // A tap while it cools down keeps it.
        stub.now += 10
        #expect(await previews.check(johnLewis) == .coolingDown(until: checked.addingTimeInterval(60)))
        #expect(previews.lastCheck(johnLewis) == record)
        // The next answer replaces it.
        stub.now += 60
        stub.outcomes = [.retryAfter(300)]
        #expect(await previews.check(johnLewis) == .rateLimited(until: stub.now.addingTimeInterval(300)))
        #expect(previews.lastCheck(johnLewis)
                == LinkPriceCheckRecord(at: stub.now, fetch: .rateLimited(until: stub.now.addingTimeInterval(300)), startsCooldown: false))
        // Signed out: nothing asked, nothing kept.
        stub.signedIn = false
        #expect(!previews.canFetch)
        #expect(await previews.check(mug) == .signedOut)
        #expect(previews.lastCheck(mug) == nil)
        #expect(stub.fetched == [johnLewis, johnLewis])
        // Memory only: the next launch (a new instance on the same cache folder) has no record, only the preview.
        stub.signedIn = true
        #expect(previews.canFetch)
        let next = stub.previews(directory: directory)
        await next.prime([johnLewis])
        #expect(next.previews[johnLewis] == casserole(gbp(19900)))
        #expect(next.lastCheck(johnLewis) == nil && next.lastChecks.isEmpty)
    }

    @Test func aCheckStoresThePreviewForTheCardAndRows() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let stub = PriceStub()
        let cached = stub.now.addingTimeInterval(-3600)
        LinkPreviewCache.write(.init(link: johnLewis, fetchedAt: cached, preview: casserole(gbp(23900))), in: directory)
        let previews = stub.previews(directory: directory)
        await previews.prime([johnLewis])
        #expect(previews.previews[johnLewis] == casserole(gbp(23900)))
        #expect(previews.fetchedAt(johnLewis) == cached)
        #expect(previews.fetchedAt(mug) == nil)
        // The check's preview is what the card and rows read next, in memory and in the cache file; a new title
        // shows on the card (the item keeps its own name: nothing here writes an item).
        stub.now += 120
        let renamed = LinkPreview(title: "Le Creuset Signature Casserole", price: gbp(19900))
        stub.outcomes = [.preview(renamed)]
        #expect(await previews.check(johnLewis) == .preview(renamed, fetchedAt: stub.now))
        #expect(previews.previews[johnLewis] == renamed)
        #expect(previews.fetchedAt(johnLewis) == stub.now)
        let entry = try #require(LinkPreviewCache.read(johnLewis, in: directory))
        #expect(entry.preview == renamed && entry.fetchedDate == stub.now)
        // Fresh now: loads answer it with no network.
        #expect(await previews.load(johnLewis).value == renamed)
        #expect(stub.fetched == [johnLewis])
        // An answer without a preview leaves the stored one shown.
        stub.now += 61
        stub.outcomes = [.unavailable]
        #expect(await previews.check(johnLewis) == .unavailable)
        #expect(previews.previews[johnLewis] == renamed)
    }

    // MARK: Writes (§2.4, §2.6)

    @Test func addingALinkSavesItsFirstPrice() async throws {
        let stub = PriceStub()
        let previews = stub.previews()
        let preview = try #require(await previews.within(kettle, limit: .seconds(3)))
        let baseline = LinkPriceRules.toSave(price: preview.price, link: kettle, fetchedAt: previews.fetchedAt(kettle), now: stub.now,
                                             existing: nil, itemLink: kettle, isEditable: true)
        #expect(baseline == LinkPriceBaseline(amountMinor: 23900, currency: "GBP", at: stub.now, key: LinkPriceBaseline.key(kettle)))
        let container = try ModelContainer(
            for: ClearList.self, UserCustomItem.self, PurchaseHistory.self, CustomEmojiMapping.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let list = ClearList(name: "Kitchen")
        container.mainContext.insert(list)
        let item = try #require(ListDetailView.insertItem(named: "Kettle", into: list, link: kettle, linkPrice: baseline,
                                                          smartSuggestions: false, learnsCustomItem: false, in: container.mainContext))
        // Set before the first push, so the full row carries all four.
        #expect(item.linkPriceBaseline == baseline)
        #expect(SyncedItemFields(item).fullBodyFields["link_price_key"] as? String == LinkPriceBaseline.key(kettle))
        // A preview with no price, or no baseline passed, saves none.
        let plain = try #require(ListDetailView.insertItem(named: "Mug", into: list, link: mug, smartSuggestions: false,
                                                           learnsCustomItem: false, in: container.mainContext))
        #expect(plain.linkPriceBaseline == nil)
        // A cached preview older than 7 days isn't the price "when added".
        let old = stub.now.addingTimeInterval(-8 * 24 * 60 * 60)
        #expect(LinkPriceRules.toSave(price: gbp(23900), link: kettle, fetchedAt: old, now: stub.now, existing: nil,
                                      itemLink: kettle, isEditable: true) == nil)
        _ = container
    }

    @Test func aLatePreviewSavesThePriceForTheSameLinkOnly() {
        let now = addedAt
        let preview = casserole(gbp(23900))
        func edits(itemLink: String?, existing: LinkPriceBaseline? = nil, preview: LinkPreview? = preview, editable: Bool = true)
            -> (name: String?, baseline: LinkPriceBaseline?) {
            LinkPriceRules.lateEdits(current: "johnlewis.com", host: "johnlewis.com", itemLink: itemLink, link: johnLewis,
                                     preview: preview, fetchedAt: now, now: now, existing: existing, isEditable: editable)
        }
        let same = edits(itemLink: johnLewis)
        #expect(same.name == "Le Creuset Casserole" && same.baseline == baselineB)
        // The link changed meanwhile: neither a name nor a price for the old link.
        #expect(edits(itemLink: mug) == (nil, nil))
        #expect(edits(itemLink: nil) == (nil, nil))
        // One that already applies is kept; a stale one is replaced.
        #expect(edits(itemLink: johnLewis, existing: baselineB).baseline == nil)
        let stale = LinkPriceBaseline(amountMinor: 100, currency: "GBP", at: addedAt, key: LinkPriceBaseline.key(mug))
        #expect(edits(itemLink: johnLewis, existing: stale).baseline == baselineB)
        // No price, no preview, or not editable (a viewer): nothing.
        #expect(edits(itemLink: johnLewis, preview: casserole(nil)).baseline == nil)
        #expect(edits(itemLink: johnLewis, preview: nil) == (nil, nil))
        #expect(edits(itemLink: johnLewis, editable: false).baseline == nil)
    }

    @Test func aLatePriceIsSavedEvenAfterARename() {
        // The person renamed the item inside the 3 s window (F1): no late name, and the price is still saved.
        let edits = LinkPriceRules.lateEdits(current: "My casserole", host: "johnlewis.com", itemLink: johnLewis, link: johnLewis,
                                             preview: casserole(gbp(23900)), fetchedAt: addedAt, now: addedAt, existing: nil,
                                             isEditable: true)
        #expect(edits.name == nil)
        #expect(edits.baseline == baselineB)
    }

    /// The add bar's late task itself (`ListDetailView.applyLatePreview`), over a real list: the late name and the late
    /// price independently, in one write, never on a viewer's list.
    @Test func theAddBarsLatePreviewSavesThePriceWithOrWithoutTheName() throws {
        let container = try ModelContainer(
            for: ClearList.self, UserCustomItem.self, PurchaseHistory.self, CustomEmojiMapping.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = container.mainContext
        let list = ClearList(name: "Kitchen")
        context.insert(list)
        let host = "johnlewis.com"
        func added() throws -> ListItem {
            try #require(ListDetailView.insertItem(named: host, into: list, link: johnLewis, smartSuggestions: false,
                                                   learnsCustomItem: false, in: context))
        }
        func late(_ preview: LinkPreview?, to item: ListItem, in list: ClearList) -> ListItem? {
            ListDetailView.applyLatePreview(preview, fetchedAt: addedAt, link: johnLewis, host: host, toItem: item.id, in: list,
                                            context: context, now: addedAt)
        }
        // Still named after the host: renamed from the title, and the price saved, in the one write.
        let named = try added()
        #expect(late(casserole(gbp(23900)), to: named, in: list) === named)
        #expect(named.name == "Le Creuset Casserole")
        #expect(named.linkPriceBaseline == baselineB)
        // Renamed by the person inside the 3 s (F1): the name they chose stays, and the price is still saved.
        let renamed = try added()
        renamed.name = "Mum's casserole"
        #expect(late(casserole(gbp(23900)), to: renamed, in: list) === renamed)
        #expect(renamed.name == "Mum's casserole")
        #expect(renamed.linkPriceBaseline == baselineB)
        // Nothing left to write: no preview, or a price already saved for the link and a name chosen.
        #expect(late(nil, to: renamed, in: list) == nil)
        #expect(late(casserole(gbp(19900)), to: renamed, in: list) == nil)
        #expect(renamed.linkPriceBaseline == baselineB)
        // A list that became view-only since: nothing at all.
        let viewing = ClearList(name: "Shared kitchen")
        context.insert(viewing)
        let theirs = try #require(ListDetailView.insertItem(named: host, into: viewing, link: johnLewis, smartSuggestions: false,
                                                            learnsCustomItem: false, in: context))
        viewing.isSharedRemotely = true
        viewing.shareRole = "viewer"
        #expect(late(casserole(gbp(23900)), to: theirs, in: viewing) == nil)
        #expect(theirs.name == host && theirs.linkPriceBaseline == nil)
        _ = container
    }

    @Test func changingOrRemovingTheLinkClearsTheBaseline() throws {
        #expect(LinkPriceRules.baselineAfterLinkChange(from: johnLewis, to: mug, existing: baselineB) == nil)
        #expect(LinkPriceRules.baselineAfterLinkChange(from: johnLewis, to: nil, existing: baselineB) == nil)
        #expect(LinkPriceRules.baselineAfterLinkChange(from: nil, to: johnLewis, existing: baselineB) == nil)
        // The same link again changes nothing.
        #expect(LinkPriceRules.baselineAfterLinkChange(from: johnLewis, to: johnLewis, existing: baselineB) == baselineB)
        // As the section writes it: the baseline and the link in the same save.
        let item = ListItem(name: "Casserole")
        item.link = johnLewis
        item.linkPriceBaseline = baselineB
        item.linkPriceBaseline = LinkPriceRules.baselineAfterLinkChange(from: item.link, to: mug, existing: item.linkPriceBaseline)
        item.link = mug
        #expect(item.linkPriceBaseline == nil)
        #expect(item.linkPriceMinor == nil && item.linkPriceCurrency == nil && item.linkPriceAt == nil && item.linkPriceKey == nil)
    }

    @Test func viewersCheckButNeverSave() async throws {
        let stub = PriceStub()
        let previews = stub.previews()
        guard case .preview(let preview, let fetchedAt) = await previews.check(johnLewis) else { Issue.record("No preview"); return }
        // A viewer's check is an ordinary request…
        #expect(stub.fetched == [johnLewis])
        #expect(LinkPriceCheck.compare(baseline: nil, link: johnLewis, current: preview.price) == .firstPrice)
        // …that writes nothing, and says so.
        #expect(LinkPriceRules.toSave(price: preview.price, link: johnLewis, fetchedAt: fetchedAt, now: stub.now, existing: nil,
                                      itemLink: johnLewis, isEditable: false) == nil)
        #expect(LinkPriceRules.toSaveAfterCommit(committedLink: johnLewis, price: preview.price, link: johnLewis, fetchedAt: fetchedAt,
                                                 now: stub.now, existing: nil, itemLink: johnLewis, isEditable: false) == nil)
        let lines = LinkPriceText.lines(.firstPrice, current: preview.price, isEditable: false, startingPriceSaved: false,
                                        locale: Locale(identifier: "en_GB"), timeZone: .gmt)
        #expect(lines.second == "No starting price was saved for this link.")
    }

    @Test func passiveViewsNeverWriteABaseline() {
        // Opening Item Details loads the preview, but the link wasn't committed by the section: no write.
        func save(committed: String?) -> LinkPriceBaseline? {
            LinkPriceRules.toSaveAfterCommit(committedLink: committed, price: gbp(23900), link: johnLewis, fetchedAt: addedAt,
                                             now: addedAt, existing: nil, itemLink: johnLewis, isEditable: true)
        }
        #expect(save(committed: nil) == nil)
        #expect(save(committed: mug) == nil)
        #expect(save(committed: johnLewis) == baselineB)
    }

    @Test func renamingKeepsTheBaseline() {
        let item = ListItem(name: "Casserole")
        item.link = johnLewis
        item.linkPriceBaseline = baselineB
        item.name = "Mum's casserole"
        #expect(item.linkPriceBaseline == baselineB)
        #expect(item.linkPriceBaseline?.applies(to: item.link) == true)
    }

    @Test func aCheckNeverRenamesTheItem() async throws {
        let stub = PriceStub()
        stub.fallback = .preview(LinkPreview(title: "A brand new title", price: gbp(19900)))
        let previews = stub.previews()
        let item = ListItem(name: "Casserole")
        item.link = johnLewis
        guard case .preview(let preview, let fetchedAt) = await previews.check(johnLewis) else { Issue.record("No preview"); return }
        // The section's whole write on a first price: the baseline, nothing else.
        item.linkPriceBaseline = LinkPriceRules.toSave(price: preview.price, link: johnLewis, fetchedAt: fetchedAt, now: stub.now,
                                                       existing: item.linkPriceBaseline, itemLink: item.link, isEditable: true)
        #expect(item.linkPriceBaseline?.amountMinor == 19900)
        #expect(item.name == "Casserole")
        #expect(previews.previews[johnLewis]?.title == "A brand new title")
    }

    // MARK: Text (§5.3, §5.4)

    @Test func resultTextsReadAsDesigned() {
        let gb = Locale(identifier: "en_GB")
        let checked = addedAt.addingTimeInterval(4 * 3600 + 24 * 60)          // 14:05 UTC
        func lines(_ comparison: LinkPriceCheck.Comparison, _ price: LinkPreview.Price?, editable: Bool = true,
                   saved: Bool = false) -> LinkPriceText.Lines {
            LinkPriceText.lines(comparison, current: price, isEditable: editable, startingPriceSaved: saved, locale: gb, timeZone: .gmt)
        }
        #expect(LinkPriceText.baselineLine(baselineB, locale: gb, timeZone: .gmt) == "Price when added: £239.00 on 3 Oct 2026")
        #expect(LinkPriceText.checkedAt(checked, locale: gb, timeZone: .gmt) == "Checked at 14:05")
        // Times are the app's (`TripText.time`, as the weather strip's "Updated 14:05"): "00:17" in en-GB, where the
        // locale's short style writes "0:17"; 12 or 24 hour as the locale has it.
        let afterMidnight = addedAt.addingTimeInterval(14 * 3600 + 36 * 60)   // 00:17 UTC on 4 Oct
        #expect(LinkPriceText.checkedAt(afterMidnight, locale: gb, timeZone: .gmt) == "Checked at 00:17")
        for id in ["en_GB", "en_US", "de_DE", "ja_JP", "ar_SA"] {
            let locale = Locale(identifier: id)
            #expect(LinkPriceText.time(afterMidnight, locale: locale, timeZone: .gmt)
                    == TripText.time(afterMidnight, zone: .gmt, locale: locale), "\(id)")
        }
        let tokyo = TimeZone(identifier: "Asia/Tokyo") ?? .gmt
        #expect(LinkPriceText.checkedAt(checked, locale: gb, timeZone: tokyo) == "Checked at 23:05")
        #expect(lines(.lower(by: 4000, was: baselineB), gbp(19900))
                == .init(first: "Now £199.00", second: "£40.00 less than when added", mark: .down))
        #expect(lines(.higher(by: 1200, was: baselineB), gbp(25100))
                == .init(first: "Now £251.00", second: "£12.00 more than when added", mark: .up))
        #expect(lines(.same(was: baselineB), gbp(23900)) == .init(first: "Now £239.00", second: "Same as when added", mark: nil))
        #expect(lines(.same(was: baselineB), gbp(23900), saved: true).second == "Saved as the starting price.")
        #expect(lines(.firstPrice, gbp(19900)) == .init(first: "Now £199.00", second: "Saved as the starting price.", mark: nil))
        #expect(lines(.firstPrice, gbp(19900), editable: false).second == "No starting price was saved for this link.")
        let euro = LinkPreview.Price(amountMinor: 22900, currency: "EUR")
        #expect(lines(.otherCurrency(was: baselineB), euro)
                == .init(first: "Now €229.00", second: "The price was in GBP when added, so it can't be compared.", mark: nil))
        #expect(lines(.noPrice(was: baselineB), nil)
                == .init(first: "No price found on the page.", second: "It was £239.00 when added on 3 Oct 2026.", mark: nil))
        #expect(lines(.noPrice(was: nil), nil) == .init(first: "No price found on the page.", second: nil, mark: nil))
        #expect(lines(.lower(by: 4000, was: baselineB), gbp(19900)).spoken == "Now £199.00. £40.00 less than when added")
        // The announcement is the result's whole text, as Android's live region reads it.
        #expect(LinkPriceText.announcement(lines(.lower(by: 4000, was: baselineB), gbp(19900)), checkedAt: checked, locale: gb,
                                           timeZone: .gmt)
                == "Now £199.00. £40.00 less than when added. Checked at 14:05")
        // A sentence that ends with a full stop isn't given a second one.
        #expect(LinkPriceText.announcement(lines(.noPrice(was: nil), nil), checkedAt: checked, locale: gb, timeZone: .gmt)
                == "No price found on the page. Checked at 14:05")
        #expect(lines(.noPrice(was: baselineB), nil).spoken
                == "No price found on the page. It was £239.00 when added on 3 Oct 2026.")
        #expect(LinkPriceText.announcement(lines(.firstPrice, gbp(19900)), checkedAt: checked, locale: gb, timeZone: .gmt)
                == "Now £199.00. Saved as the starting price. Checked at 14:05")
        // Failures.
        let now = addedAt
        #expect(LinkPriceText.failure(.unavailable, now: now) == "Couldn't check the price. Try again later.")
        #expect(LinkPriceText.failure(.offline, now: now) == "You're offline. Try again when you're connected.")
        #expect(LinkPriceText.failure(.rateLimited(until: now.addingTimeInterval(10)), now: now) == "Too many checks. Try again in 1 min.")
        #expect(LinkPriceText.failure(.rateLimited(until: now.addingTimeInterval(121)), now: now) == "Too many checks. Try again in 3 min.")
        #expect(LinkPriceText.failure(.rateLimited(until: now.addingTimeInterval(-5)), now: now) == "Too many checks. Try again in 1 min.")
        #expect(LinkPriceText.failure(.preview(casserole(nil), fetchedAt: now), now: now) == nil)
    }

    #if DEBUG
    @Test func uiTestRepliesAnswerOnlyTheKettleInOrder() async throws {
        let kettle = UITestLinkPriceReplies.link
        #expect(kettle == "https://www.example.com/kettle" && UITestLinkPriceReplies.launchKey == "clearlist.uiTestLinkPriceReplies")
        func priced(_ minor: Int64) -> LinkPreviewOutcome { .preview(LinkPreview(title: "Kettle 1.7L", price: gbp(minor))) }
        #expect(UITestLinkPriceReplies.outcomes("") == nil)
        #expect(UITestLinkPriceReplies.outcomes(" , ") == nil)
        #expect(UITestLinkPriceReplies.outcomes("2499, none,unavailable,offline,limited,0,cheap")
                == [priced(2499), .preview(LinkPreview(title: "Kettle 1.7L")), .unavailable, .offline, .retryAfter(180),
                    .unavailable, .unavailable])
        let suite = "link-price-replies-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        #expect(UITestLinkPriceReplies.previewsIfRequested(defaults: defaults) == nil)
        // One reply per request, in order: the add bar's preview, then the check.
        defaults.set("2499,1999", forKey: UITestLinkPriceReplies.launchKey)
        let previews = try #require(UITestLinkPriceReplies.previewsIfRequested(defaults: defaults))
        #expect(previews.canFetch)
        #expect(await previews.load(kettle).value == LinkPreview(title: "Kettle 1.7L", price: gbp(2499)))
        guard case .preview(let checked, _) = await previews.check(kettle) else { Issue.record("No preview"); return }
        #expect(checked.price == gbp(1999))
        // Any other link is unavailable.
        #expect(await previews.check("https://example.com/other") == .unavailable)
        // The last reply repeats.
        defaults.set("none", forKey: UITestLinkPriceReplies.launchKey)
        let again = try #require(UITestLinkPriceReplies.previewsIfRequested(defaults: defaults))
        #expect(await again.load(kettle).value == LinkPreview(title: "Kettle 1.7L"))
        guard case .preview(let repeated, _) = await again.check(kettle) else { Issue.record("No preview"); return }
        #expect(repeated == LinkPreview(title: "Kettle 1.7L"))
    }
    #endif
}
