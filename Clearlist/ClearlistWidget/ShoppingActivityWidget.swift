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

// MARK: - Lock Screen / Banner View

private struct ShoppingLockScreenView: View {
    let context: ActivityViewContext<ShoppingActivityAttributes>

    private var progress: CGFloat {
        context.attributes.totalItems > 0
            ? CGFloat(context.state.checkedCount) / CGFloat(context.attributes.totalItems)
            : 0
    }

    private var accentColor: Color {
        Color(hex: context.attributes.accentColorHex)
    }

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
        VStack(alignment: .leading, spacing: 10) {
            // ── Header row ───────────────────────────────────────────
            HStack(spacing: 14) {
                // Progress ring
                ZStack {
                    Circle()
                        .stroke(accentColor.opacity(0.2), lineWidth: 5)
                    Circle()
                        .trim(from: 0, to: progress)
                        .stroke(accentColor, style: StrokeStyle(lineWidth: 5, lineCap: .round))
                        .rotationEffect(.degrees(-90))
                    Text(context.attributes.listEmoji)
                        .font(.system(size: 22))
                }
                .frame(width: 54, height: 54)

                VStack(alignment: .leading, spacing: 3) {
                    Text(context.attributes.mode == .combined ? "Combined Shopping" : "Shopping")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.secondary)
                    Text(context.attributes.listName)
                        .font(.system(size: 17, weight: .bold))
                        .lineLimit(1)
                    HStack(spacing: 4) {
                        Text("\(context.state.checkedCount) of \(context.attributes.totalItems) items")
                            .font(.system(size: 13))
                            .foregroundStyle(.secondary)
                        if let aisle = context.state.currentAisle {
                            Text("·")
                                .foregroundStyle(.tertiary)
                            Text(aisle)
                                .font(.system(size: 13))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                    // Aisle progress + estimated total
                    HStack(spacing: 8) {
                        if let ap = context.state.aisleProgress, let ta = context.state.totalAisles {
                            Text("Aisle \(ap)/\(ta)")
                                .font(.system(size: 11))
                                .foregroundStyle(.tertiary)
                        }
                        if let total = context.state.estimatedTotal, total > 0 {
                            Text("~\(total, specifier: "%.2f")")
                                .font(.system(size: 11, weight: .medium, design: .rounded))
                                .foregroundStyle(accentColor)
                        }
                    }
                }

                Spacer(minLength: 0)
            }

            // ── Interactive item rows (lock-screen pick-up) ──────────
            //
            // Tap-to-check works without unlocking for non-sensitive intents.
            // We show up to 3 items from the current aisle to keep the banner
            // within the ~160pt lock-screen limit.
            if let items = context.state.currentAisleItems, !items.isEmpty {
                VStack(spacing: 6) {
                    ForEach(items.prefix(3), id: \.id) { item in
                        Button(intent: ToggleItemIntent(
                            listID: item.listID,
                            itemID: item.id,
                            isChecked: item.isChecked
                        )) {
                            HStack(spacing: 10) {
                                Image(systemName: item.isChecked ? "checkmark.circle.fill" : "circle")
                                    .font(.system(size: 18, weight: .semibold))
                                    .foregroundStyle(item.isChecked ? accentColor : .secondary)
                                    .frame(width: 22, height: 22)

                                Text(item.emoji)
                                    .font(.system(size: 16))

                                Text(item.name)
                                    .font(.system(size: 14, weight: .medium))
                                    .foregroundStyle(item.isChecked ? .secondary : .primary)
                                    .strikethrough(item.isChecked, color: .secondary)
                                    .lineLimit(1)

                                Spacer(minLength: 0)
                            }
                            .padding(.horizontal, 10)
                            .padding(.vertical, 7)
                            .background(
                                RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    .fill(accentColor.opacity(item.isChecked ? 0.05 : 0.10))
                            )
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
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

            let progress = context.attributes.totalItems > 0
                ? CGFloat(context.state.checkedCount) / CGFloat(context.attributes.totalItems)
                : CGFloat(0)
            let accentColor = Color(hex: context.attributes.accentColorHex)

            return DynamicIsland {

                // ── Expanded: leading ────────────────────────────────────
                DynamicIslandExpandedRegion(.leading) {
                    expandedLeading(context: context)
                }

                // ── Expanded: trailing ───────────────────────────────────
                DynamicIslandExpandedRegion(.trailing) {
                    expandedTrailing(context: context, accentColor: accentColor)
                }

                // ── Expanded: bottom ─────────────────────────────────────
                DynamicIslandExpandedRegion(.bottom) {
                    expandedBottom(context: context, progress: progress, accentColor: accentColor)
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
            Text("\(context.state.checkedCount)/\(context.attributes.totalItems)")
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
    private func expandedTrailing(context: ActivityViewContext<ShoppingActivityAttributes>, accentColor: Color) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            VStack(alignment: .trailing, spacing: 2) {
                Text("\(context.state.checkedCount)/\(context.attributes.totalItems)")
                    .font(.system(size: 20, weight: .bold, design: .rounded))
                    .monospacedDigit()
                if let total = context.state.estimatedTotal, total > 0 {
                    Text("~\(total, specifier: "%.2f")")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(accentColor)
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
    private func expandedBottom(
        context: ActivityViewContext<ShoppingActivityAttributes>,
        progress: CGFloat,
        accentColor: Color
    ) -> some View {
        switch context.attributes.mode {
        case .solo, .combined:
            VStack(spacing: 6) {
                // Interactive item list — tap to check off
                if let items = context.state.currentAisleItems, !items.isEmpty {
                    ForEach(items.prefix(3), id: \.id) { item in
                        Button(intent: ToggleItemIntent(
                            listID: item.listID,
                            itemID: item.id,
                            isChecked: item.isChecked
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
                            .fill(accentColor)
                            .frame(width: max(0, geo.size.width * progress))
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
