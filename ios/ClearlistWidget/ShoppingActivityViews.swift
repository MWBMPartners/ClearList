//
//  ShoppingActivityViews.swift
//  ClearlistWidget
//
//  What the Shopping Live Activity draws (docs/widgets/DESIGN.md §6.1, §3.3, W31): the Lock Screen card, the
//  Dynamic Island's presentations and the Watch's supplemental `.small` layout. Each view takes the activity's
//  attributes, its state and a `WidgetLook` as plain values, so the widget draws them from an `ActivityViewContext`
//  and the in-app gallery and the previews draw the same views in every style.
//
//  Item names here come from this device: the app's own state, or, for a remote count update (W27), the App Group
//  snapshot (`ContentState.fillingRemoteRows`). A push never carries a name.
//
//  Copy marked OWNER REVIEW: "left", "Done", "Shopping", "Combined Shopping", "Next:", "collected", "All collected".
//  None of it is a promise.
//

#if canImport(ActivityKit)
import SwiftUI
import WidgetKit
import ActivityKit
import AppIntents

// MARK: - Lock Screen card

struct ShoppingCardView: View {
    let attributes: ShoppingActivityAttributes
    let state: ShoppingActivityAttributes.ContentState
    let look: WidgetLook

    var body: some View {
        Group {
            switch attributes.mode {
            case .solo, .combined: shopping
            case .receiptScan: receiptScan
            }
        }
        .foregroundStyle(look.text)
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
    }

    private var presentation: ShoppingActivityPresentation { ShoppingActivityPresentation(attributes, state) }

    private var shopping: some View {
        let shopping = presentation
        return HStack(spacing: 16) {
            // The ring with the next item's emoji, and "5 left" under it.
            VStack(spacing: 2) {
                WidgetRing(look: look, progress: shopping.fraction, diameter: 54,
                           lineWidth: look.style == .ledger ? 1.5 : 5) {
                    Text(shopping.emoji).font(.system(size: 22))
                }
                Text(shopping.leftText)
                    .font(look.countFont(12))
                    .foregroundStyle(look.secondaryText)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 3) {
                Text("\(attributes.mode == .combined ? "Combined Shopping" : "Shopping") · \(attributes.listName)")
                    .font(look.font(12, weight: .medium))
                    .foregroundStyle(look.secondaryText)
                    .lineLimit(1)
                Text(shopping.headline)
                    .font(look.font(17, weight: .bold))
                    .lineLimit(2)
                    .minimumScaleFactor(0.85)
                    .accessibilityLabel(shopping.accessibilityLabel)
                HStack(spacing: 4) {
                    // The noun agrees with the total ("1 of 1 item", "2 of 3 items"), as shopping mode says it.
                    Text("\(shopping.collected) of ^[\(shopping.total) item](inflect: true)")
                        .font(look.font(14))
                        .foregroundStyle(look.secondaryText)
                        .accessibilityHidden(true)
                    if let aisle = state.currentAisle {
                        Text("·").foregroundStyle(look.secondaryText).accessibilityHidden(true)
                        Text(aisle).font(look.font(14)).foregroundStyle(look.secondaryText).lineLimit(1)
                    }
                }
                HStack(spacing: 8) {
                    if let done = state.aisleProgress, let all = state.totalAisles {
                        Text("Aisle \(done)/\(all)")
                            .font(look.font(12))
                            .foregroundStyle(look.secondaryText)
                    }
                    if let total = state.estimatedTotal, total > 0 {
                        Text("~\(total.asCurrency)")
                            .font(look.countFont(12))
                            .foregroundStyle(look.accentText)
                            .accessibilityLabel("Estimated total \(total.asCurrency)")
                    }
                }
            }
            Spacer(minLength: 0)
        }
    }

    private var receiptScan: some View {
        HStack(spacing: 16) {
            ZStack {
                Circle().fill(Color.blue.opacity(0.15))
                Text("🧾").font(.system(size: 26))
            }
            .frame(width: 54, height: 54)
            VStack(alignment: .leading, spacing: 3) {
                Text("Scanning Receipt")
                    .font(look.font(12, weight: .medium))
                    .foregroundStyle(look.secondaryText)
                if let store = state.scanStoreName {
                    Text(store).font(look.font(17, weight: .bold)).lineLimit(1)
                } else {
                    Text("Detecting items…").font(look.font(17, weight: .bold))
                }
                if let found = state.scanItemsFound {
                    Text("^[\(found) item](inflect: true) found")
                        .font(look.font(14))
                        .foregroundStyle(look.secondaryText)
                }
            }
            Spacer(minLength: 0)
        }
    }
}

// MARK: - Watch Smart Stack (supplemental `.small`, §6.4)

/// The ring 36 with the left count, then "Next: X" at 15. The Watch's canvas is black in every style (§3.3), so the
/// accent is the island's.
struct ShoppingSmallView: View {
    let attributes: ShoppingActivityAttributes
    let state: ShoppingActivityAttributes.ContentState
    let look: WidgetLook

    var body: some View {
        let shopping = ShoppingActivityPresentation(attributes, state)
        HStack(spacing: 8) {
            IslandRing(look: look, progress: shopping.fraction, diameter: 36, lineWidth: 4) {
                IslandCount(look: look, shopping: shopping, size: 13)
            }
            Text(shopping.headline)
                .font(look.font(15, weight: .semibold))
                .foregroundStyle(.white)
                .lineLimit(2)
                .minimumScaleFactor(0.8)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(shopping.accessibilityLabel)
    }
}

// MARK: - The island's parts (always black; the accent is W31's)

/// A progress ring on black: the island's accent over a white track.
struct IslandRing<Center: View>: View {
    let look: WidgetLook
    let progress: Double
    let diameter: CGFloat
    let lineWidth: CGFloat
    @ViewBuilder let center: Center

    var body: some View {
        ZStack {
            Circle().stroke(Color.white.opacity(0.22), lineWidth: lineWidth)
            Circle()
                .trim(from: 0, to: min(max(progress, 0), 1))
                .stroke(look.islandAccent, style: StrokeStyle(lineWidth: lineWidth, lineCap: look.ringCap))
                .rotationEffect(.degrees(-90))
            center
        }
        .frame(width: diameter, height: diameter)
    }
}

/// The ring's centre: the count of items left, or a check once everything is collected.
struct IslandCount: View {
    let look: WidgetLook
    let shopping: ShoppingActivityPresentation
    let size: CGFloat

    var body: some View {
        Group {
            if shopping.isComplete {
                Image(systemName: "checkmark").font(.system(size: size - 1, weight: .bold))
            } else {
                Text("\(shopping.left)").font(look.countFont(size)).monospacedDigit()
            }
        }
        .foregroundStyle(.white)
        .lineLimit(1)
        .minimumScaleFactor(0.6)
    }
}

/// The Dynamic Island's presentations of the shopping activity, as plain views (§6.1, §3.3).
enum ShoppingIsland {

    @ViewBuilder
    static func compactLeading(_ attributes: ShoppingActivityAttributes, look: WidgetLook) -> some View {
        Text(attributes.mode == .receiptScan ? "🧾" : attributes.listEmoji)
            .font(.system(size: 16))
            .padding(.leading, 2)
            .accessibilityHidden(true)
    }

    @ViewBuilder
    static func compactTrailing(_ attributes: ShoppingActivityAttributes,
                                _ state: ShoppingActivityAttributes.ContentState, look: WidgetLook) -> some View {
        switch attributes.mode {
        case .solo, .combined:
            let shopping = ShoppingActivityPresentation(attributes, state)
            IslandRing(look: look, progress: shopping.fraction, diameter: 22, lineWidth: 3) {
                IslandCount(look: look, shopping: shopping, size: 11)
            }
            .padding(.trailing, 2)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(shopping.accessibilityLabel)
        case .receiptScan:
            Text("\(state.scanItemsFound ?? 0)")
                .font(look.countFont(12))
                .foregroundStyle(look.islandAccent)
                .padding(.trailing, 2)
        }
    }

    @ViewBuilder
    static func minimal(_ attributes: ShoppingActivityAttributes,
                        _ state: ShoppingActivityAttributes.ContentState, look: WidgetLook) -> some View {
        switch attributes.mode {
        case .solo, .combined:
            let shopping = ShoppingActivityPresentation(attributes, state)
            IslandRing(look: look, progress: shopping.fraction, diameter: 20, lineWidth: 2.5) {
                IslandCount(look: look, shopping: shopping, size: 10)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(shopping.accessibilityLabel)
        case .receiptScan:
            Text("🧾").font(.system(size: 14))
        }
    }

    @ViewBuilder
    static func expandedLeading(_ attributes: ShoppingActivityAttributes,
                                _ state: ShoppingActivityAttributes.ContentState, look: WidgetLook) -> some View {
        switch attributes.mode {
        case .solo, .combined:
            Text(attributes.listEmoji)
                .font(.system(size: 34))
                .padding(.leading, 4)
                .accessibilityHidden(true)
        case .receiptScan:
            HStack(spacing: 8) {
                Text("🧾").font(.system(size: 32))
                VStack(alignment: .leading, spacing: 2) {
                    Text(state.scanStoreName ?? "Scanning…")
                        .font(look.font(15, weight: .bold)).foregroundStyle(.white).lineLimit(1)
                    Text("Receipt scanner").font(look.font(12)).foregroundStyle(.white.opacity(0.7))
                }
            }
            .padding(.leading, 4)
        }
    }

    @ViewBuilder
    static func expandedCenter(_ attributes: ShoppingActivityAttributes,
                               _ state: ShoppingActivityAttributes.ContentState, look: WidgetLook) -> some View {
        switch attributes.mode {
        case .solo, .combined:
            let shopping = ShoppingActivityPresentation(attributes, state)
            VStack(spacing: 1) {
                Text(attributes.listName)
                    .font(look.font(15, weight: .semibold))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                Text(shopping.leftText)
                    .font(look.countFont(12))
                    .foregroundStyle(.white.opacity(0.7))
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(shopping.accessibilityLabel)
        case .receiptScan:
            EmptyView()
        }
    }

    @ViewBuilder
    static func expandedTrailing(_ attributes: ShoppingActivityAttributes,
                                 _ state: ShoppingActivityAttributes.ContentState, look: WidgetLook) -> some View {
        switch attributes.mode {
        case .solo, .combined:
            // The basket total, when there is one: a remote update has none until the app's next local update.
            if let total = state.estimatedTotal, total > 0 {
                Text("~\(total.asCurrency)")
                    .font(look.countFont(15))
                    .foregroundStyle(look.islandAccent)
                    .padding(.trailing, 4)
                    .accessibilityLabel("Estimated total \(total.asCurrency)")
            }
        case .receiptScan:
            VStack(alignment: .trailing, spacing: 2) {
                Text("\(state.scanItemsFound ?? 0)")
                    .font(look.countFont(20)).foregroundStyle(look.islandAccent).monospacedDigit()
                Text((state.scanItemsFound ?? 0) == 1 ? "item" : "items")
                    .font(look.font(11)).foregroundStyle(.white.opacity(0.7))
            }
            .padding(.trailing, 4)
        }
    }

    @ViewBuilder
    static func expandedBottom(_ attributes: ShoppingActivityAttributes,
                               _ state: ShoppingActivityAttributes.ContentState, look: WidgetLook) -> some View {
        switch attributes.mode {
        case .solo, .combined:
            let shopping = ShoppingActivityPresentation(attributes, state)
            let nextIndex = state.nextItemIndex
            VStack(spacing: 3) {
                // Up to three rows, each a tick button; by position, as rows merged from several lists can repeat an id.
                ForEach(state.islandRows(limit: 3), id: \.index) { row in
                    IslandRow(item: row.item, isNext: row.index == nextIndex, look: look,
                              accountScope: attributes.accountScope ?? "")
                }
                IslandBar(look: look, progress: shopping.fraction)
            }
        case .receiptScan:
            Capsule().fill(Color.blue.opacity(0.3))
                .frame(height: 4)
                .padding(.horizontal, 4)
                .padding(.bottom, 6)
        }
    }
}

/// One tick row of the expanded island: a button, or plain text when this person's tick would be refused.
private struct IslandRow: View {
    let item: LiveActivityItem
    let isNext: Bool
    let look: WidgetLook
    let accountScope: String

    var body: some View {
        if item.isTickable {
            Button(intent: ToggleItemIntent(listID: item.listID, itemID: item.id, isChecked: item.isChecked,
                                            accountScope: accountScope)) {
                row
            }
            .buttonStyle(.plain)
            .accessibilityLabel(item.name)
            .accessibilityValue(item.isChecked ? "Collected" : "Not collected")
        } else {
            row
                .accessibilityLabel(item.name)
                .accessibilityValue(item.isChecked ? "Collected" : "Not collected")
        }
    }

    private var row: some View {
        let accent = look.islandAccent
        return HStack(spacing: 6) {
            glyph(accent)
            Text(item.emoji).font(.system(size: 12))
            Text(item.name)
                .font(look.font(12, weight: isNext ? .semibold : .regular))
                .foregroundStyle(item.isChecked ? .white.opacity(0.55) : .white)
                .lineLimit(1)
            Spacer()
        }
        .padding(.horizontal, 6)
        .padding(.vertical, 1)
        .background(isNext && item.isTickable ? accent.opacity(0.2) : Color.clear,
                    in: RoundedRectangle(cornerRadius: look.style == .ledger ? 0 : 99, style: .continuous))
    }

    /// The checkbox in the style's shape: a square in Ledger, a circle elsewhere; a 4 pt bullet when not tickable.
    @ViewBuilder
    private func glyph(_ accent: Color) -> some View {
        if !item.isTickable {
            Circle().fill(.white.opacity(0.55)).frame(width: 4, height: 4).frame(width: 14, height: 14)
        } else if item.isChecked {
            if look.style == .ledger {
                Image(systemName: "checkmark.square.fill").font(.system(size: 14)).foregroundStyle(accent)
            } else {
                Image(systemName: "checkmark.circle.fill").font(.system(size: 14)).foregroundStyle(accent)
            }
        } else {
            let color = isNext ? accent : Color.white.opacity(0.7)
            if look.style == .ledger {
                Image(systemName: "square").font(.system(size: 14)).foregroundStyle(color)
            } else {
                Image(systemName: "circle").font(.system(size: 14)).foregroundStyle(color)
            }
        }
    }
}

/// The 4 pt progress bar at the foot of the expanded island.
private struct IslandBar: View {
    let look: WidgetLook
    let progress: Double

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                bar.fill(Color.white.opacity(0.22))
                bar.fill(look.islandAccent).frame(width: max(0, geo.size.width * min(max(progress, 0), 1)))
            }
        }
        .frame(height: 4)
        .padding(.horizontal, 4)
        .padding(.bottom, 6)
    }

    private var bar: some Shape { RoundedRectangle(cornerRadius: look.style == .ledger ? 0 : 2) }
}
// MARK: - Samples (previews and the in-app gallery)

extension ShoppingActivityAttributes {
    static let preview = ShoppingActivityAttributes(
        listID: "preview", listName: "Groceries", listEmoji: "🛒",
        totalItems: 12, accentColorHex: "#34C759", mode: .solo
    )
}

extension ShoppingActivityAttributes.ContentState {
    static let nextUp = Self(
        checkedCount: 3, currentAisle: "🍎 Produce", estimatedTotal: 8.4, aisleProgress: 1, totalAisles: 5,
        currentAisleItems: [
            LiveActivityItem(id: "1", listID: "preview", name: "Mango", emoji: "🥭", isChecked: false),
            LiveActivityItem(id: "2", listID: "preview", name: "Bananas", emoji: "🍌", isChecked: false),
            LiveActivityItem(id: "3", listID: "preview", name: "Free-range eggs", emoji: "🥚", isChecked: false, canTick: false)
        ],
        totalItems: 12
    )
    static let allCollected = Self(checkedCount: 12, currentAisle: nil, totalItems: 12)
}

/// Compact, minimal and expanded, drawn on black in one look: what the previews and the gallery show of the island.
struct IslandSample: View {
    let attributes: ShoppingActivityAttributes
    let state: ShoppingActivityAttributes.ContentState
    let look: WidgetLook

    var body: some View {
        VStack(spacing: 8) {
            HStack {
                ShoppingIsland.compactLeading(attributes, look: look)
                Spacer()
                ShoppingIsland.compactTrailing(attributes, state, look: look)
                ShoppingIsland.minimal(attributes, state, look: look)
            }
            HStack(alignment: .center) {
                ShoppingIsland.expandedLeading(attributes, state, look: look)
                Spacer()
                ShoppingIsland.expandedCenter(attributes, state, look: look)
                Spacer()
                ShoppingIsland.expandedTrailing(attributes, state, look: look)
            }
            ShoppingIsland.expandedBottom(attributes, state, look: look)
        }
        .padding(12)
        .background(Color.black, in: RoundedRectangle(cornerRadius: 32, style: .continuous))
        .foregroundStyle(.white)
    }
}
#endif
