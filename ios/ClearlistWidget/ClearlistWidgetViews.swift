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
            VStack(spacing: 10) {
                // Budget ring when the list has a spend target, otherwise check-off progress.
                // budgetUsageRatio is finite; clamping keeps the ring and the Int below in range.
                let ratio = s.budgetUsageRatio.map { min(max($0, 0), 9.99) }
                let ringValue = ratio.map { min($0, 1) } ?? s.progress
                ZStack {
                    Circle()
                        .stroke(ringColor(s).opacity(0.18), lineWidth: 7)

                    Circle()
                        .trim(from: 0, to: ringValue)
                        .stroke(ringColor(s), style: StrokeStyle(lineWidth: 7, lineCap: .round))
                        .rotationEffect(.degrees(-90))

                    VStack(spacing: 0) {
                        if let ratio {
                            Text("\(Int((ratio * 100).rounded()))%")
                                .font(.system(size: 22, weight: .bold, design: .rounded))
                            Text("budget")
                                .font(.system(size: 10, weight: .medium, design: .rounded))
                                .foregroundStyle(.secondary)
                        } else {
                            Text("\(s.checkedCount)")
                                .font(.system(size: 24, weight: .bold, design: .rounded))
                            Text("of \(s.totalCount)")
                                .font(.system(size: 11, weight: .medium, design: .rounded))
                                .foregroundStyle(.secondary)
                        }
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
            // The ring, count, emoji and name are one sentence, not four fragments.
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(s.spokenSummary)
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
            let event = liveEvent(s, at: entry.date)
            // The countdown row takes one item row's place.
            let unchecked = s.items.filter { !$0.isChecked }.prefix(event == nil ? 4 : 3)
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
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(s.spokenSummary)
                .padding(.bottom, 6)

                if let event {
                    WidgetEventCountdown(eventDate: event, now: entry.date, color: accent(s))
                        .padding(.bottom, 5)
                }

                Divider().padding(.bottom, 5)

                // ── Item rows ────────────────────────────────────────────
                ForEach(Array(unchecked)) { item in
                    HStack(spacing: 6) {
                        Text(item.emoji).font(.system(size: 15))
                        Text(item.name)
                            .font(.system(size: 13))
                            .lineLimit(1)
                        Spacer()
                        if item.isPending == true {
                            // Waiting for an admin's approval (OWNER REVIEW).
                            Image(systemName: "clock").font(.system(size: 11)).foregroundStyle(.secondary)
                        }
                        if !item.quantityText.isEmpty {
                            Text(item.quantityText)
                                .font(.system(size: 11))
                                .foregroundStyle(.secondary)
                        }
                    }
                    .padding(.vertical, 2)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(item.quantityText.isEmpty ? "\(item.emoji) \(item.name)" : "\(item.emoji) \(item.name), \(item.quantityText)")
                    .accessibilityValue(item.isPending == true ? "Waiting for approval" : "")
                }

                Spacer(minLength: 4)

                // ── Accent line ──────────────────────────────────────────
                accent(s)
                    .frame(height: 3)
                    .clipShape(Capsule())
                    .opacity(0.65)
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
            let event = liveEvent(s, at: entry.date)
            let unchecked = s.items.filter { !$0.isChecked }.prefix(event == nil ? 8 : 7)
            VStack(alignment: .leading, spacing: 0) {

                // ── Header ──────────────────────────────────────────────
                HStack(spacing: 5) {
                    Text(s.emoji).font(.system(size: 17))
                    Text(s.name)
                        .font(.system(size: 17, weight: .bold))
                        .lineLimit(1)
                    Spacer()
                    Text("\(s.checkedCount) of \(s.totalCount)")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(s.spokenSummary)
                .padding(.bottom, 8)

                if let event {
                    WidgetEventCountdown(eventDate: event, now: entry.date, color: accent(s))
                        .padding(.bottom, 6)
                }

                Divider().padding(.bottom, 6)

                // ── Interactive item rows ────────────────────────────────
                ForEach(Array(unchecked)) { item in
                    Button(intent: ToggleItemIntent(listID: s.id, itemID: item.id, isChecked: item.isChecked, accountScope: s.accountScope ?? "")) {
                        HStack(spacing: 8) {
                            Image(systemName: item.isPending == true ? "clock" : "circle")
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
                    .accessibilityLabel(item.quantityText.isEmpty ? "\(item.emoji) \(item.name)" : "\(item.emoji) \(item.name), \(item.quantityText)")
                    .accessibilityHint(item.isPending == true ? "Waiting for approval" : "Collects it")
                    .disabled(!s.allowsChanges || item.isPending == true)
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

// MARK: - Event Countdown

/// The list's event: "2 days, 14 hours" far out, a ticking timer in its final
/// day, then "It's time!". The provider adds timeline entries at each change.
private struct WidgetEventCountdown: View {
    let eventDate: Date
    let now: Date
    let color: Color

    var body: some View {
        HStack(spacing: 4) {
            if EventPhase(date: eventDate, now: now) == .upcoming {
                Image(systemName: "timer")
                if eventDate.timeIntervalSince(now) <= 86_400 {
                    Text(timerInterval: now...eventDate, countsDown: true)
                        .monospacedDigit()
                } else {
                    Text(eventDate, style: .relative)
                }
            } else {
                Image(systemName: "party.popper.fill")
                Text("It's time!")
            }
        }
        .font(.system(size: 12, weight: .semibold, design: .rounded))
        .foregroundStyle(color)
        .lineLimit(1)
    }
}

// MARK: - Empty State

private struct WidgetEmptyStateView: View {
    var body: some View {
        VStack(spacing: 8) {
            Image(systemName: "checklist")
                .font(.system(size: 30))
                .foregroundStyle(.secondary)
            Text("Open ClearList to sync lists")
                .font(.system(size: 12))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
    }
}

// MARK: - Helpers

/// Deep link URL for tapping the widget — opens the specific list in the app.
private func listURL(_ s: WidgetListSnapshot) -> URL {
    s.deepLink
}

/// The list's event date while its countdown still shows (until the celebration ends).
private func liveEvent(_ s: WidgetListSnapshot, at now: Date) -> Date? {
    s.liveEvent(at: now)
}

/// Accent color from the list's hex string.
private func accent(_ s: WidgetListSnapshot) -> Color {
    Color(hex: s.accentColorHex)
}

/// Budget ring goes orange near the limit and red once spend passes it.
private func ringColor(_ s: WidgetListSnapshot) -> Color {
    guard let ratio = s.budgetUsageRatio else { return accent(s) }
    if ratio >= 1 { return .red }
    if ratio >= 0.8 { return .orange }
    return accent(s)
}

// MARK: - Previews

#Preview("Small", as: .systemSmall) {
    ClearlistWidget()
} timeline: {
    ClearlistEntry(date: .now, snapshot: .sampleData)
}

#Preview("Medium", as: .systemMedium) {
    ClearlistWidget()
} timeline: {
    ClearlistEntry(date: .now, snapshot: .sampleData)
}

#Preview("Large", as: .systemLarge) {
    ClearlistWidget()
} timeline: {
    ClearlistEntry(date: .now, snapshot: .sampleData)
}
