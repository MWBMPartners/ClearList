//
//  ClearlistWidgetViews.swift
//  ClearlistWidget
//
//  All three widget size views plus shared helpers and WidgetKit previews.
//

import WidgetKit
import SwiftUI
import AppIntents

// MARK: - Entry View (dispatches by family)

struct ClearlistWidgetEntryView: View {
    let entry: ClearlistEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        switch family {
        case .systemSmall:  SmallWidgetView(entry: entry)
        case .systemMedium: MediumWidgetView(entry: entry)
        case .systemLarge:  LargeWidgetView(entry: entry)
        default:            SmallWidgetView(entry: entry)
        }
    }
}

// MARK: - Small Widget
//
// Circular progress ring · checked/total count · list emoji + name

struct SmallWidgetView: View {
    let entry: ClearlistEntry

    var body: some View {
        if let s = entry.snapshot {
            let hasBudget = s.budgetRatio != nil
            VStack(spacing: 10) {
                // Progress ring — dual when budget is set, single otherwise
                ZStack {
                    // Outer budget ring (only when budget is set)
                    if let ratio = s.budgetRatio, let statusHex = s.budgetStatusHex {
                        Circle()
                            .stroke(Color(hex: statusHex).opacity(0.14), lineWidth: 4)
                        Circle()
                            .trim(from: 0, to: CGFloat(min(ratio, 1.0)))
                            .stroke(Color(hex: statusHex),
                                    style: StrokeStyle(lineWidth: 4, lineCap: .round))
                            .rotationEffect(.degrees(-90))
                    }

                    // Inner item-completion ring
                    Circle()
                        .stroke(accent(s).opacity(0.18), lineWidth: 7)
                        .padding(hasBudget ? 10 : 0)
                    Circle()
                        .trim(from: 0, to: s.progress)
                        .stroke(accent(s), style: StrokeStyle(lineWidth: 7, lineCap: .round))
                        .rotationEffect(.degrees(-90))
                        .padding(hasBudget ? 10 : 0)

                    // Center text
                    VStack(spacing: 0) {
                        Text("\(s.checkedCount)")
                            .font(.system(size: 24, weight: .bold, design: .rounded))
                        Text("/ \(s.totalCount)")
                            .font(.system(size: 11, weight: .medium, design: .rounded))
                            .foregroundStyle(.secondary)
                    }
                }
                .frame(width: 82, height: 82)

                // List label
                HStack(spacing: 4) {
                    Text(s.emoji)
                        .font(.system(size: 13))
                    Text(s.name)
                        .font(.system(size: 12, weight: .semibold))
                        .lineLimit(1)
                }
            }
            .widgetURL(listURL(s))
        } else {
            WidgetEmptyStateView()
        }
    }
}

// MARK: - Medium Widget
//
// Header (emoji, name, progress text) · up to 4 unchecked items · accent line

struct MediumWidgetView: View {
    let entry: ClearlistEntry

    var body: some View {
        if let s = entry.snapshot {
            let unchecked = s.items.filter { !$0.isChecked }.prefix(4)
            VStack(alignment: .leading, spacing: 0) {

                // ── Header ──────────────────────────────────────────────
                HStack(spacing: 5) {
                    Text(s.emoji).font(.system(size: 15))
                    Text(s.name)
                        .font(.system(size: 15, weight: .bold))
                        .lineLimit(1)
                    Spacer()
                    Text("\(s.checkedCount) of \(s.totalCount)")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }
                .padding(.bottom, 6)

                Divider().padding(.bottom, 5)

                // ── Item rows ────────────────────────────────────────────
                ForEach(Array(unchecked)) { item in
                    HStack(spacing: 6) {
                        Text(item.emoji).font(.system(size: 15))
                        Text(item.name)
                            .font(.system(size: 13))
                            .lineLimit(1)
                        Spacer()
                        if !item.quantityText.isEmpty {
                            Text(item.quantityText)
                                .font(.system(size: 11))
                                .foregroundStyle(.secondary)
                        }
                    }
                    .padding(.vertical, 2)
                }

                Spacer(minLength: 4)

                // ── Budget bar (when budget set) or accent line ──────────
                if let ratio = s.budgetRatio, let statusHex = s.budgetStatusHex {
                    VStack(spacing: 3) {
                        GeometryReader { geo in
                            ZStack(alignment: .leading) {
                                Capsule()
                                    .fill(Color(hex: statusHex).opacity(0.14))
                                Capsule()
                                    .fill(Color(hex: statusHex))
                                    .frame(width: max(0, geo.size.width * CGFloat(min(ratio, 1.0))))
                            }
                        }
                        .frame(height: 4)

                        if let spent = s.estimatedTotal, let budget = s.budget {
                            HStack {
                                Text("£\(String(format: "%.0f", spent)) of £\(String(format: "%.0f", budget))")
                                    .font(.system(size: 9, weight: .medium))
                                    .foregroundStyle(.secondary)
                                Spacer()
                                Text("\(Int(min(ratio * 100, 100)))%")
                                    .font(.system(size: 9, weight: .semibold))
                                    .foregroundStyle(Color(hex: statusHex))
                            }
                        }
                    }
                } else {
                    accent(s)
                        .frame(height: 3)
                        .clipShape(Capsule())
                        .opacity(0.65)
                }
            }
            .widgetURL(listURL(s))
        } else {
            WidgetEmptyStateView()
        }
    }
}

// MARK: - Large Widget
//
// Header · up to 8 unchecked items with interactive checkboxes · progress bar

struct LargeWidgetView: View {
    let entry: ClearlistEntry

    var body: some View {
        if let s = entry.snapshot {
            let unchecked = s.items.filter { !$0.isChecked }.prefix(8)
            VStack(alignment: .leading, spacing: 0) {

                // ── Header ──────────────────────────────────────────────
                HStack(spacing: 5) {
                    Text(s.emoji).font(.system(size: 17))
                    Text(s.name)
                        .font(.system(size: 17, weight: .bold))
                        .lineLimit(1)
                    Spacer()
                    Text("\(s.checkedCount) / \(s.totalCount)")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }
                .padding(.bottom, 8)

                Divider().padding(.bottom, 6)

                // ── Interactive item rows ────────────────────────────────
                ForEach(Array(unchecked)) { item in
                    Button(intent: ToggleItemIntent(listID: s.id, itemID: item.id, isChecked: item.isChecked)) {
                        HStack(spacing: 8) {
                            Image(systemName: "circle")
                                .font(.system(size: 15))
                                .foregroundStyle(accent(s).opacity(0.6))

                            Text(item.emoji).font(.system(size: 14))

                            Text(item.name)
                                .font(.system(size: 14))
                                .lineLimit(1)

                            Spacer()

                            if !item.quantityText.isEmpty {
                                Text(item.quantityText)
                                    .font(.system(size: 12))
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .padding(.vertical, 4)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }

                Spacer(minLength: 6)

                // ── Progress bar ────────────────────────────────────────
                GeometryReader { geo in
                    ZStack(alignment: .leading) {
                        Capsule().fill(.quaternary)
                        Capsule()
                            .fill(accent(s))
                            .frame(width: max(0, geo.size.width * s.progress))
                    }
                }
                .frame(height: 5)
            }
            .widgetURL(listURL(s))
        } else {
            WidgetEmptyStateView()
        }
    }
}

// MARK: - Empty State

private struct WidgetEmptyStateView: View {
    var body: some View {
        VStack(spacing: 8) {
            Image(systemName: "checklist")
                .font(.system(size: 30))
                .foregroundStyle(.secondary)
            Text("Open Clearlist\nto sync lists")
                .font(.system(size: 12))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
    }
}

// MARK: - Helpers

/// Deep link URL for tapping the widget — opens the specific list in the app.
private func listURL(_ s: WidgetListSnapshot) -> URL {
    URL(string: "clearlist://list?id=\(s.id)") ?? URL(string: "clearlist://")!
}

/// Accent color from the list's hex string.
private func accent(_ s: WidgetListSnapshot) -> Color {
    Color(hex: s.accentColorHex)
}

// MARK: - Previews

#if !os(watchOS)
#Preview("Small", as: .systemSmall) {
    ClearlistWidget()
} timeline: {
    ClearlistEntry(date: .now, snapshot: .sampleData, configuration: SelectListIntent())
}

#Preview("Medium", as: .systemMedium) {
    ClearlistWidget()
} timeline: {
    ClearlistEntry(date: .now, snapshot: .sampleData, configuration: SelectListIntent())
}

#Preview("Large", as: .systemLarge) {
    ClearlistWidget()
} timeline: {
    ClearlistEntry(date: .now, snapshot: .sampleData, configuration: SelectListIntent())
}
#endif
