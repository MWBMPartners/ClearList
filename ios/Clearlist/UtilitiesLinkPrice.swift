//
//  UtilitiesLinkPrice.swift
//  Clearlist
//
//  The link price check (holiday plan M9.11, docs/plans/designs/M9e-link-price-check.md): the price an item's
//  page had when its link was added (the baseline, four synced item columns), when it's written, and what a check
//  shows against it. Pure: no network, no SwiftData. Android ports these as `core/model` `LinkPriceBaseline` and
//  `core/features-logic` `LinkPriceCheck` under the same names.
//

import Foundation

// MARK: - Baseline (§2.1)

/// The price an item's page had when its link was added, or when it was first checked. Stored flat on `ListItem`
/// (`linkPriceMinor`, `linkPriceCurrency`, `linkPriceAt`, `linkPriceKey`) and synced as one group, the four
/// `list_items.link_price_*` columns (20261107200100). It belongs to the link it was read from: `key` is that
/// link's, so a baseline left behind by a link change is stale and ignored (`applies(to:)`, §2.5).
nonisolated struct LinkPriceBaseline: Hashable, Codable, Sendable {
    /// In the currency's minor unit (`MinorUnits`), 1…`LinkPreview.maxAmountMinor`.
    var amountMinor: Int64
    /// ISO 4217, three ASCII capitals.
    var currency: String
    /// When the price was read, in whole seconds.
    var at: Date
    /// `LinkPriceBaseline.key(link)` of the link it was read from.
    var key: String

    /// The first 16 lowercase hex digits of SHA-256 of the link's UTF-8, as stored: the preview cache's file name
    /// (`LinkPreviewCache.key`) cut short. The server's CHECK is `^[0-9a-f]{16}$`.
    static func key(_ link: String) -> String {
        String(LinkPreviewCache.key(link).prefix(ServerBounds.linkPriceKeyLength))
    }

    /// True only for a link whose key is this one's; never for nil (an item without a link has no baseline).
    func applies(to link: String?) -> Bool {
        guard let link else { return false }
        return key == Self.key(link)
    }

    /// All four within bounds (`ServerBounds.linkPrice`), else nil: never part of one.
    static func bounded(minor: Int64?, currency: String?, at: Date?, key: String?) -> LinkPriceBaseline? {
        ServerBounds.linkPrice(minor: minor, currency: currency, at: at, key: key)
    }

    /// From a validated preview's price, read at `fetchedAt` (cut to whole seconds), for `link`; nil without a price
    /// (or with one outside the bounds).
    static func from(_ price: LinkPreview.Price?, link: String, fetchedAt: Date) -> LinkPriceBaseline? {
        guard let price else { return nil }
        return bounded(minor: price.amountMinor, currency: price.currency, at: fetchedAt, key: key(link))
    }
}

// MARK: - When a baseline is written (§2.4)

nonisolated enum LinkPriceRules {
    /// The baseline to write for a preview of `link` fetched at `fetchedAt`, or nil to write nothing. Only for an item
    /// this person can edit, a preview with a price, a fetch within the preview cache's freshness of `now`
    /// (`LinkPreviewCache.freshFor`, 7 days: a months-old cached price isn't the price "when added"), the item's link
    /// still `link`, and no baseline that already applies to it (a stale one is replaced). The add bar, the Link
    /// section's commit and Check Price Now's `firstPrice` all decide through here; nothing else writes one.
    static func toSave(price: LinkPreview.Price?, link: String, fetchedAt: Date?, now: Date,
                       existing: LinkPriceBaseline?, itemLink: String?, isEditable: Bool) -> LinkPriceBaseline? {
        guard isEditable, let price, let fetchedAt, itemLink == link,
              now.timeIntervalSince(fetchedAt) < LinkPreviewCache.freshFor,
              existing?.applies(to: link) != true else { return nil }
        return LinkPriceBaseline.from(price, link: link, fetchedAt: fetchedAt)
    }

    /// What the item's baseline becomes when its link goes from `old` to `new` (§2.4 rule 2, §2.6): cleared by any
    /// change of link (a different one, none), kept when the link is the same.
    static func baselineAfterLinkChange(from old: String?, to new: String?, existing: LinkPriceBaseline?) -> LinkPriceBaseline? {
        old == new ? existing : nil
    }

    /// The Link section's save once its preview has loaded (§2.4 rule 2): only for a link this section committed
    /// (`committedLink == link`), never for one merely on view, so opening Item Details writes nothing.
    static func toSaveAfterCommit(committedLink: String?, price: LinkPreview.Price?, link: String, fetchedAt: Date?, now: Date,
                                  existing: LinkPriceBaseline?, itemLink: String?, isEditable: Bool) -> LinkPriceBaseline? {
        guard committedLink == link else { return nil }
        return toSave(price: price, link: link, fetchedAt: fetchedAt, now: now, existing: existing, itemLink: itemLink,
                      isEditable: isEditable)
    }

    /// The add bar's late task (§2.4 rule 1): a preview that came after the 3 s wait may rename the item (while it is
    /// still named after the host) and save its price, **independently**: a rename the person made (so no late name)
    /// no longer ends the task. Both nil when there's nothing to write; the caller writes them in one save and pushes once.
    static func lateEdits(current: String, host: String, itemLink: String?, link: String, preview: LinkPreview?,
                          fetchedAt: Date?, now: Date, existing: LinkPriceBaseline?,
                          isEditable: Bool) -> (name: String?, baseline: LinkPriceBaseline?) {
        (LinkItemNaming.lateName(current: current, host: host, itemLink: itemLink, link: link, title: preview?.title),
         toSave(price: preview?.price, link: link, fetchedAt: fetchedAt, now: now, existing: existing, itemLink: itemLink,
                isEditable: isEditable))
    }
}

// MARK: - What a check shows (§4.3)

nonisolated enum LinkPriceCheck {
    /// A checked price against the item's baseline.
    enum Comparison: Equatable, Sendable {
        /// Cheaper than when added, by `by` minor units.
        case lower(by: Int64, was: LinkPriceBaseline)
        /// Dearer than when added, by `by` minor units.
        case higher(by: Int64, was: LinkPriceBaseline)
        case same(was: LinkPriceBaseline)
        /// A price, and no baseline that applies to the link: it can become the starting price.
        case firstPrice
        /// Another currency: shown, never compared or converted, and the baseline is kept (decision P5).
        case otherCurrency(was: LinkPriceBaseline)
        /// The page had no price; an applicable baseline is shown with it.
        case noPrice(was: LinkPriceBaseline?)
    }

    /// `current` (the checked page's price) against `baseline`, which counts only when it applies to `link`: a stale
    /// baseline, or one on an item without a link, compares as none.
    static func compare(baseline: LinkPriceBaseline?, link: String?, current: LinkPreview.Price?) -> Comparison {
        let was = baseline.flatMap { $0.applies(to: link) ? $0 : nil }
        guard let current else { return .noPrice(was: was) }
        guard let was else { return .firstPrice }
        guard current.currency == was.currency else { return .otherCurrency(was: was) }
        if current.amountMinor < was.amountMinor { return .lower(by: was.amountMinor - current.amountMinor, was: was) }
        if current.amountMinor > was.amountMinor { return .higher(by: current.amountMinor - was.amountMinor, was: was) }
        return .same(was: was)
    }
}

// MARK: - Texts (§5.3, §5.4, §6)

/// Every string the price block shows, built away from the views so they're unit-tested. Amounts are
/// `MinorUnits.text`, dates the device's, times the app's (`TripText.time`, as the weather strip's "Updated 14:05"); the
/// tests pin en-GB. Android ports the same strings by name (`item_link_price_*`).
nonisolated enum LinkPriceText {
    /// The arrow that repeats a result's meaning; the words carry it, so it is decorative.
    enum Mark: Equatable, Sendable {
        case down
        case up
    }

    /// A result as the block shows it: a first line, an optional second, an optional arrow on the second.
    struct Lines: Equatable, Sendable {
        var first: String
        var second: String?
        var mark: Mark?

        /// The lines read aloud as sentences (`announcement` adds when the page was checked).
        var spoken: String { LinkPriceText.sentences([first, second].compactMap { $0 }) }
    }

    /// `parts` read as sentences, joined with ". ": a part that already ends with a full stop ("No price found on the
    /// page.") doesn't get a second one before the next.
    static func sentences(_ parts: [String]) -> String {
        parts.enumerated()
            .map { index, part in index < parts.count - 1 && part.hasSuffix(".") ? String(part.dropLast()) : part }
            .joined(separator: ". ")
    }

    static func date(_ date: Date, locale: Locale = .current, timeZone: TimeZone = .current) -> String {
        date.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted, locale: locale, timeZone: timeZone))
    }

    /// "14:05": the app's times (`TripText.time`, hour and minute, 12 or 24 hour from the locale), never the locale's
    /// short style, which writes "0:17" in en-GB where the rest of the app writes "00:17".
    static func time(_ date: Date, locale: Locale = .current, timeZone: TimeZone = .current) -> String {
        TripText.time(date, zone: timeZone, locale: locale)
    }

    /// `Price when added: £239.00 on 3 Oct 2026`
    static func baselineLine(_ was: LinkPriceBaseline, locale: Locale = .current, timeZone: TimeZone = .current) -> String {
        "Price when added: \(MinorUnits.text(was.amountMinor, code: was.currency, locale: locale)) on "
            + date(was.at, locale: locale, timeZone: timeZone)
    }

    /// `Checked at 14:05`
    static func checkedAt(_ at: Date, locale: Locale = .current, timeZone: TimeZone = .current) -> String {
        "Checked at \(time(at, locale: locale, timeZone: timeZone))"
    }

    /// What VoiceOver announces when a check finds a page (§5.7): the result's text as its combined element reads it,
    /// `Checked at` included. Android's result node says the same (its content description, a polite live region).
    static func announcement(_ lines: Lines, checkedAt at: Date, locale: Locale = .current,
                             timeZone: TimeZone = .current) -> String {
        sentences([lines.first, lines.second, checkedAt(at, locale: locale, timeZone: timeZone)].compactMap { $0 })
    }

    /// The two lines of a price that was found (§5.3). `startingPriceSaved` is true for the presentation in which
    /// the check saved the price as the starting one: its result then reads as the saved sentence, not as `same`.
    static func lines(_ comparison: LinkPriceCheck.Comparison, current: LinkPreview.Price?, isEditable: Bool,
                      startingPriceSaved: Bool, locale: Locale = .current, timeZone: TimeZone = .current) -> Lines {
        func money(_ minor: Int64, _ code: String) -> String { MinorUnits.text(minor, code: code, locale: locale) }
        let now = current.map { "Now \(money($0.amountMinor, $0.currency))" } ?? ""
        switch comparison {
        case .lower(let by, let was):
            return Lines(first: now, second: "\(money(by, was.currency)) less than when added", mark: .down)
        case .higher(let by, let was):
            return Lines(first: now, second: "\(money(by, was.currency)) more than when added", mark: .up)
        case .same:
            return Lines(first: now, second: startingPriceSaved ? "Saved as the starting price." : "Same as when added")
        case .firstPrice:
            return Lines(first: now, second: isEditable ? "Saved as the starting price."
                                                         : "No starting price was saved for this link.")
        case .otherCurrency(let was):
            return Lines(first: now, second: "The price was in \(was.currency) when added, so it can't be compared.")
        case .noPrice(let was):
            return Lines(first: "No price found on the page.",
                         second: was.map {
                             "It was \(money($0.amountMinor, $0.currency)) when added on \(date($0.at, locale: locale, timeZone: timeZone))."
                         })
        }
    }

    /// The one line of a check that got no preview (§5.4); nil for a preview. `now` is when the answer came.
    static func failure(_ fetch: LinkPriceFetch, now: Date) -> String? {
        switch fetch {
        case .unavailable: return "Couldn't check the price. Try again later."
        case .offline: return "You're offline. Try again when you're connected."
        case .rateLimited(let until): return "Too many checks. Try again in \(minutes(until: until, from: now)) min."
        case .preview, .coolingDown, .signedOut: return nil
        }
    }

    /// Whole minutes left, rounded up, at least 1.
    static func minutes(until: Date, from now: Date) -> Int {
        max(1, Int((until.timeIntervalSince(now) / 60).rounded(.up)))
    }
}
