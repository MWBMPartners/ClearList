//
//  ShoppingActivityWidget.swift
//  ClearlistWidget
//
//  Live Activity UI for Shopping Mode.
//  Supports three modes: solo shopping, combined lists, and receipt scanning.
//  Lock screen: progress ring + list name + checked/total + current aisle.
//  Dynamic Island: compact (emoji / count), expanded (name + items/progress), minimal (emoji).
//

#if canImport(ActivityKit)
import WidgetKit
import SwiftUI
import ActivityKit
import AppIntents

private extension ActivityViewContext where Attributes == ShoppingActivityAttributes {
    /// The live total (a combined session can change size), else the count at start.
    var totalItems: Int { state.totalItems ?? attributes.totalItems }
    var progress: CGFloat { totalItems > 0 ? min(max(CGFloat(state.checkedCount) / CGFloat(totalItems), 0), 1) : 0 }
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
        HStack(spacing: 16) {
            // Progress ring
            ZStack {
                Circle()
                    .stroke(context.accentColor.opacity(0.2), lineWidth: 5)
                Circle()
                    .trim(from: 0, to: context.progress)
                    .stroke(context.accentColor, style: StrokeStyle(lineWidth: 5, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                Text(context.attributes.listEmoji)
                    .font(.system(size: 22))
            }
            .frame(width: 54, height: 54)

            // Text info
            VStack(alignment: .leading, spacing: 3) {
                Text(context.attributes.mode == .combined ? "Combined Shopping" : "Shopping")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                Text(context.attributes.listName)
                    .font(.system(size: 17, weight: .bold))
                    .lineLimit(1)
                HStack(spacing: 4) {
                    Text("\(context.state.checkedCount) of \(context.totalItems) items")
                        .font(.system(size: 14))
                        .foregroundStyle(.secondary)
                    if let aisle = context.state.currentAisle {
                        Text("·")
                            .foregroundStyle(.tertiary)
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
                    Text("\(found) items found")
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

                // ── Expanded: bottom ─────────────────────────────────────
                DynamicIslandExpandedRegion(.bottom) {
                    expandedBottom(context: context)
                }

            } compactLeading: {
                compactLeading(context: context)

            } compactTrailing: {
                compactTrailing(context: context)

            } minimal: {
                Text(context.attributes.listEmoji)
                    .font(.system(size: 14))
            }
        }
    }

    // MARK: - Compact Views

    @ViewBuilder
    private func compactLeading(context: ActivityViewContext<ShoppingActivityAttributes>) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            Text(context.attributes.listEmoji)
                .font(.system(size: 16))
                .padding(.leading, 2)
        case .receiptScan:
            Text("🧾")
                .font(.system(size: 16))
                .padding(.leading, 2)
        }
    }

    @ViewBuilder
    private func compactTrailing(context: ActivityViewContext<ShoppingActivityAttributes>) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            Text("\(context.state.checkedCount)/\(context.totalItems)")
                .font(.system(size: 12, weight: .bold, design: .rounded))
                .monospacedDigit()
                .padding(.trailing, 2)
        case .receiptScan:
            Text("\(context.state.scanItemsFound ?? 0)")
                .font(.system(size: 12, weight: .bold, design: .rounded))
                .monospacedDigit()
                .padding(.trailing, 2)
        }
    }

    // MARK: - Expanded Views

    @ViewBuilder
    private func expandedLeading(context: ActivityViewContext<ShoppingActivityAttributes>) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            HStack(spacing: 8) {
                Text(context.attributes.listEmoji)
                    .font(.system(size: 32))
                VStack(alignment: .leading, spacing: 2) {
                    Text(context.attributes.listName)
                        .font(.system(size: 15, weight: .bold))
                        .lineLimit(1)
                    if let aisle = context.state.currentAisle {
                        Text(aisle)
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
            }
            .padding(.leading, 4)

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
    private func expandedTrailing(context: ActivityViewContext<ShoppingActivityAttributes>) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            VStack(alignment: .trailing, spacing: 2) {
                Text("\(context.state.checkedCount)/\(context.totalItems)")
                    .font(.system(size: 20, weight: .bold, design: .rounded))
                    .monospacedDigit()
                if let total = context.state.estimatedTotal, total > 0 {
                    Text("~\(total.asCurrency)")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(context.accentColor)
                        .accessibilityLabel("Estimated total \(total.asCurrency)")
                } else {
                    Text("collected")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.trailing, 4)

        case .receiptScan:
            VStack(alignment: .trailing, spacing: 2) {
                Text("\(context.state.scanItemsFound ?? 0)")
                    .font(.system(size: 20, weight: .bold, design: .rounded))
                    .monospacedDigit()
                Text("items")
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
            VStack(spacing: 6) {
                // Interactive item list — tap to check off
                if let items = context.state.currentAisleItems, !items.isEmpty {
                    // By position: rows merged from several lists could repeat an item ID.
                    ForEach(Array(items.prefix(3).enumerated()), id: \.offset) { _, item in
                        Button(intent: ToggleItemIntent(
                            listID: item.listID,
                            itemID: item.id,
                            isChecked: item.isChecked,
                            accountScope: context.attributes.accountScope ?? ""
                        )) {
                            HStack(spacing: 6) {
                                Image(systemName: item.isChecked ? "checkmark.circle.fill" : "circle")
                                    .font(.system(size: 14))
                                    .foregroundStyle(item.isChecked ? .green : .secondary)
                                Text(item.emoji)
                                    .font(.system(size: 12))
                                Text(item.name)
                                    .font(.system(size: 12))
                                    .lineLimit(1)
                                Spacer()
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }

                // Progress bar
                GeometryReader { geo in
                    ZStack(alignment: .leading) {
                        Capsule().fill(.quaternary)
                        Capsule()
                            .fill(context.accentColor)
                            .frame(width: max(0, geo.size.width * context.progress))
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
#endif
