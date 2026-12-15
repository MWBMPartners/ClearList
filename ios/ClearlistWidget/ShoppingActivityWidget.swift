//
//  ShoppingActivityWidget.swift
//  ClearlistWidget
//
//  Live Activity UI for Shopping Mode.
//  Supports three modes: solo shopping, combined lists, and receipt scanning.
//  While shopping, every presentation leads with the next item to pick up:
//  Lock screen: progress ring around its emoji + "Next: name" + checked/total + current aisle.
//  Dynamic Island: compact (emoji / name and count), expanded (name + aisle rows/progress),
//  minimal (emoji).
//

#if canImport(ActivityKit)
import WidgetKit
import SwiftUI
import ActivityKit
import AppIntents

private extension ActivityViewContext where Attributes == ShoppingActivityAttributes {
    var shopping: ShoppingActivityPresentation { ShoppingActivityPresentation(attributes, state) }
    var accentColor: Color { Color(hex: attributes.accentColorHex) }
}

// MARK: - Lock Screen / Banner View

private struct ShoppingLockScreenView: View {
    let context: ActivityViewContext<ShoppingActivityAttributes>

    var body: some View {
        switch context.attributes.mode {
        case .solo, .combined:
            shoppingLockScreen
        case .receiptScan:
            receiptScanLockScreen
        }
    }

    // MARK: Shopping Lock Screen

    private var shoppingLockScreen: some View {
        let shopping = context.shopping
        return HStack(spacing: 16) {
            // Progress ring
            ZStack {
                Circle()
                    .stroke(context.accentColor.opacity(0.2), lineWidth: 5)
                Circle()
                    .trim(from: 0, to: shopping.fraction)
                    .stroke(context.accentColor, style: StrokeStyle(lineWidth: 5, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                Text(shopping.emoji)
                    .font(.system(size: 22))
            }
            .frame(width: 54, height: 54)
            .accessibilityHidden(true)

            // Text info
            VStack(alignment: .leading, spacing: 3) {
                Text("\(context.attributes.mode == .combined ? "Combined Shopping" : "Shopping") · \(context.attributes.listName)")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                Text(shopping.headline)
                    .font(.system(size: 17, weight: .bold))
                    .lineLimit(2)
                    .minimumScaleFactor(0.85)
                    .accessibilityLabel(shopping.accessibilityLabel)
                HStack(spacing: 4) {
                    // The noun agrees with the total ("1 of 1 item", "2 of 3 items"), as shopping mode says it.
                    Text("\(shopping.collected) of ^[\(shopping.total) item](inflect: true)")
                        .font(.system(size: 14))
                        .foregroundStyle(.secondary)
                        .accessibilityHidden(true)
                    if let aisle = context.state.currentAisle {
                        Text("·")
                            .foregroundStyle(.tertiary)
                            .accessibilityHidden(true)
                        Text(aisle)
                            .font(.system(size: 14))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
                // Aisle progress + estimated total
                HStack(spacing: 8) {
                    if let ap = context.state.aisleProgress, let ta = context.state.totalAisles {
                        Text("Aisle \(ap)/\(ta)")
                            .font(.system(size: 12))
                            .foregroundStyle(.tertiary)
                    }
                    if let total = context.state.estimatedTotal, total > 0 {
                        Text("~\(total.asCurrency)")
                            .font(.system(size: 12, weight: .medium, design: .rounded))
                            .foregroundStyle(context.accentColor)
                            .accessibilityLabel("Estimated total \(total.asCurrency)")
                    }
                }
            }

            Spacer()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
    }

    // MARK: Receipt Scan Lock Screen

    private var receiptScanLockScreen: some View {
        HStack(spacing: 16) {
            ZStack {
                Circle()
                    .fill(Color.blue.opacity(0.15))
                Text("🧾")
                    .font(.system(size: 26))
            }
            .frame(width: 54, height: 54)

            VStack(alignment: .leading, spacing: 3) {
                Text("Scanning Receipt")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                if let store = context.state.scanStoreName {
                    Text(store)
                        .font(.system(size: 17, weight: .bold))
                        .lineLimit(1)
                } else {
                    Text("Detecting items…")
                        .font(.system(size: 17, weight: .bold))
                }
                if let found = context.state.scanItemsFound {
                    Text("^[\(found) item](inflect: true) found")
                        .font(.system(size: 14))
                        .foregroundStyle(.secondary)
                }
            }

            Spacer()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
    }
}

// MARK: - Live Activity Widget

struct ShoppingLiveActivity: Widget {

    var body: some WidgetConfiguration {
        ActivityConfiguration(for: ShoppingActivityAttributes.self) { context in

            // Lock screen / notification banner
            ShoppingLockScreenView(context: context)
                .activityBackgroundTint(Color.systemBackground)
                .activitySystemActionForegroundColor(.primary)

        } dynamicIsland: { context in
            DynamicIsland {

                // ── Expanded: leading ────────────────────────────────────
                DynamicIslandExpandedRegion(.leading) {
                    expandedLeading(context: context)
                }

                // ── Expanded: trailing ───────────────────────────────────
                DynamicIslandExpandedRegion(.trailing) {
                    expandedTrailing(context: context)
                }

                // ── Expanded: center ─────────────────────────────────────
                DynamicIslandExpandedRegion(.center) {
                    expandedCenter(context: context)
                }

                // ── Expanded: bottom ─────────────────────────────────────
                DynamicIslandExpandedRegion(.bottom) {
                    expandedBottom(context: context)
                }

            } compactLeading: {
                compactLeading(context: context)

            } compactTrailing: {
                compactTrailing(context: context)

            } minimal: {
                minimal(context: context)
            }
        }
    }

    // MARK: - Compact & Minimal Views

    @ViewBuilder
    private func compactLeading(context: ActivityViewContext<ShoppingActivityAttributes>) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            Text(context.shopping.emoji)
                .font(.system(size: 16))
                .padding(.leading, 2)
                .accessibilityHidden(true)
        case .receiptScan:
            Text("🧾")
                .font(.system(size: 16))
                .padding(.leading, 2)
        }
    }

    /// The next item's name, with the count only when the island has room for both.
    @ViewBuilder
    private func compactTrailing(context: ActivityViewContext<ShoppingActivityAttributes>) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            let shopping = context.shopping
            Group {
                if let next = shopping.nextItem {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 4) {
                            compactName(next.name)
                            compactCount(shopping.countText)
                        }
                        compactName(next.name)
                    }
                } else if shopping.isComplete {
                    Text("Done")
                        .font(.system(size: 12, weight: .bold, design: .rounded))
                        .foregroundStyle(.green)
                } else {
                    compactCount(shopping.countText)
                }
            }
            .padding(.trailing, 2)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(shopping.accessibilityLabel)
        case .receiptScan:
            compactCount("\(context.state.scanItemsFound ?? 0)")
                .padding(.trailing, 2)
        }
    }

    private func compactName(_ name: String) -> some View {
        Text(name)
            .font(.system(size: 13, weight: .semibold))
            .lineLimit(1)
            .truncationMode(.tail)
            .minimumScaleFactor(0.8)
    }

    private func compactCount(_ count: String) -> some View {
        Text(count)
            .font(.system(size: 12, weight: .bold, design: .rounded))
            .monospacedDigit()
            .foregroundStyle(.secondary)
            .lineLimit(1)
    }

    @ViewBuilder
    private func minimal(context: ActivityViewContext<ShoppingActivityAttributes>) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            Text(context.shopping.emoji)
                .font(.system(size: 14))
                .accessibilityLabel(context.shopping.accessibilityLabel)
        case .receiptScan:
            Text("🧾")
                .font(.system(size: 14))
        }
    }

    // MARK: - Expanded Views

    @ViewBuilder
    private func expandedLeading(context: ActivityViewContext<ShoppingActivityAttributes>) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            Text(context.shopping.emoji)
                .font(.system(size: 34))
                .padding(.leading, 4)
                .accessibilityHidden(true)

        case .receiptScan:
            HStack(spacing: 8) {
                Text("🧾")
                    .font(.system(size: 32))
                VStack(alignment: .leading, spacing: 2) {
                    Text(context.state.scanStoreName ?? "Scanning…")
                        .font(.system(size: 15, weight: .bold))
                        .lineLimit(1)
                    Text("Receipt scanner")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.leading, 4)
        }
    }

    @ViewBuilder
    private func expandedCenter(context: ActivityViewContext<ShoppingActivityAttributes>) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            VStack(spacing: 1) {
                Text(context.shopping.title)
                    .font(.system(size: 16, weight: .bold))
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .minimumScaleFactor(0.85)
                    .accessibilityLabel(context.shopping.accessibilityLabel)
                if let aisle = context.state.currentAisle {
                    Text(aisle)
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
        case .receiptScan:
            EmptyView()
        }
    }

    @ViewBuilder
    private func expandedTrailing(context: ActivityViewContext<ShoppingActivityAttributes>) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            VStack(alignment: .trailing, spacing: 2) {
                Text(context.shopping.countText)
                    .font(.system(size: 20, weight: .bold, design: .rounded))
                    .monospacedDigit()
                    .accessibilityHidden(true)
                if let total = context.state.estimatedTotal, total > 0 {
                    Text("~\(total.asCurrency)")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(context.accentColor)
                        .accessibilityLabel("Estimated total \(total.asCurrency)")
                } else {
                    Text("collected")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                        .accessibilityHidden(true)
                }
            }
            .padding(.trailing, 4)

        case .receiptScan:
            VStack(alignment: .trailing, spacing: 2) {
                Text("\(context.state.scanItemsFound ?? 0)")
                    .font(.system(size: 20, weight: .bold, design: .rounded))
                    .monospacedDigit()
                Text((context.state.scanItemsFound ?? 0) == 1 ? "item" : "items")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
            }
            .padding(.trailing, 4)
        }
    }

    @ViewBuilder
    private func expandedBottom(context: ActivityViewContext<ShoppingActivityAttributes>) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            let nextIndex = context.state.nextItemIndex
            VStack(spacing: 3) {
                // Interactive item list — tap to check off; the next item (named above) is highlighted.
                // By position: rows merged from several lists could repeat an item ID.
                ForEach(context.state.islandRows(limit: 3), id: \.index) { row in
                    let item = row.item
                    let isNext = row.index == nextIndex
                    Button(intent: ToggleItemIntent(
                        listID: item.listID,
                        itemID: item.id,
                        isChecked: item.isChecked,
                        accountScope: context.attributes.accountScope ?? ""
                    )) {
                        HStack(spacing: 6) {
                            Image(systemName: item.isChecked ? "checkmark.circle.fill" : "circle")
                                .font(.system(size: 14))
                                .foregroundStyle(item.isChecked ? Color.green : isNext ? context.accentColor : Color.secondary)
                            Text(item.emoji)
                                .font(.system(size: 12))
                            Text(item.name)
                                .font(.system(size: 12, weight: isNext ? .semibold : .regular))
                                .lineLimit(1)
                            Spacer()
                        }
                        .padding(.horizontal, 6)
                        .padding(.vertical, 1)
                        .background(isNext ? context.accentColor.opacity(0.2) : Color.clear, in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(item.name)
                    .accessibilityValue(item.isChecked ? "Collected" : "Not collected")
                }

                // Progress bar
                GeometryReader { geo in
                    ZStack(alignment: .leading) {
                        Capsule().fill(.quaternary)
                        Capsule()
                            .fill(context.accentColor)
                            .frame(width: max(0, geo.size.width * context.shopping.fraction))
                    }
                }
                .frame(height: 4)
                .padding(.horizontal, 4)
                .padding(.bottom, 6)
            }

        case .receiptScan:
            // Indeterminate-style bar for scanning
            GeometryReader { geo in
                Capsule()
                    .fill(Color.blue.opacity(0.3))
            }
            .frame(height: 4)
            .padding(.horizontal, 4)
            .padding(.bottom, 6)
        }
    }
}

// MARK: - Previews

private extension ShoppingActivityAttributes {
    static let preview = ShoppingActivityAttributes(
        listID: "preview", listName: "Groceries", listEmoji: "🛒",
        totalItems: 12, accentColorHex: "#34C759", mode: .solo
    )
}

private extension ShoppingActivityAttributes.ContentState {
    static let nextUp = Self(
        checkedCount: 3, currentAisle: "🍎 Produce", estimatedTotal: 8.4, aisleProgress: 1, totalAisles: 5,
        currentAisleItems: [
            LiveActivityItem(id: "1", listID: "preview", name: "Mango", emoji: "🥭", isChecked: false),
            LiveActivityItem(id: "2", listID: "preview", name: "Bananas", emoji: "🍌", isChecked: false),
            LiveActivityItem(id: "3", listID: "preview", name: "Free-range eggs", emoji: "🥚", isChecked: false)
        ],
        totalItems: 12
    )
    static let allCollected = Self(checkedCount: 12, currentAisle: nil, totalItems: 12)
}

#Preview("Lock Screen", as: .content, using: ShoppingActivityAttributes.preview) {
    ShoppingLiveActivity()
} contentStates: {
    ShoppingActivityAttributes.ContentState.nextUp
    ShoppingActivityAttributes.ContentState.allCollected
}

#Preview("Compact", as: .dynamicIsland(.compact), using: ShoppingActivityAttributes.preview) {
    ShoppingLiveActivity()
} contentStates: {
    ShoppingActivityAttributes.ContentState.nextUp
    ShoppingActivityAttributes.ContentState.allCollected
}

#Preview("Expanded", as: .dynamicIsland(.expanded), using: ShoppingActivityAttributes.preview) {
    ShoppingLiveActivity()
} contentStates: {
    ShoppingActivityAttributes.ContentState.nextUp
    ShoppingActivityAttributes.ContentState.allCollected
}

#Preview("Minimal", as: .dynamicIsland(.minimal), using: ShoppingActivityAttributes.preview) {
    ShoppingLiveActivity()
} contentStates: {
    ShoppingActivityAttributes.ContentState.nextUp
}
#endif
