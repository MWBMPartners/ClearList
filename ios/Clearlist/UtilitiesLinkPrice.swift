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
