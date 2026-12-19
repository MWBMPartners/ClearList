//
//  ClearlistWidgetViews.swift
//  ClearlistWidget
//
//  All three widget size views plus shared helpers and WidgetKit previews, drawn in the chosen style
//  (docs/widgets/DESIGN.md §3): the colours, type, radii and row counts come from `WidgetLook`, the parts from
//  WidgetComponents.swift.
//

import WidgetKit
import SwiftUI
import AppIntents

// MARK: - Entry View (dispatches by family)

struct ClearlistWidgetEntryView: View {
    let entry: ClearlistEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        WidgetStyled(option: entry.style, appStyleRaw: entry.appStyleRaw,
                     listHex: entry.snapshot?.accentColorHex ?? Self.fallbackHex) { look in
            switch family {
            case .systemMedium: MediumWidgetView(entry: entry, look: look)
            case .systemLarge:  LargeWidgetView(entry: entry, look: look)
            default:            SmallWidgetView(entry: entry, look: look)
            }
        }
    }

    /// The app's own indigo, for the empty state.
    private static let fallbackHex = "#5856D6"
}

// MARK: - Small Widget
//
// Circular progress ring · checked/total count · list emoji + name

struct SmallWidgetView: View {
    let entry: ClearlistEntry
    let look: WidgetLook

    var body: some View {
        if let s = entry.snapshot {
            VStack(spacing: 10) {
                // Budget ring when the list has a spend target, otherwise check-off progress.
                // budgetUsageRatio is finite; clamping keeps the ring and the Int below in range.
                let ratio = s.budgetUsageRatio.map { min(max($0, 0), 9.99) }
                let ringValue = ratio.map { min($0, 1) } ?? s.progress
                WidgetRing(look: look, progress: ringValue, diameter: look.pt(82, compact: 76),
                           lineWidth: look.smallRingStroke, progressColor: budgetColor(s)) {
                    VStack(spacing: 0) {
                        if let ratio {
                            Text("\(Int((ratio * 100).rounded()))%")
                                .font(look.countFont(look.pt(22, compact: 20)))
                            Text("budget")
                                .font(look.font(10, weight: .medium))
                                .foregroundStyle(look.secondaryText)
                        } else {
                            Text("\(s.checkedCount)")
                                .font(look.countFont(look.style == .tint ? 26 : look.pt(24, compact: 22)))
                                .widgetAccentable()
                            Text("of \(s.totalCount)")
                                .font(look.font(11, weight: .medium))
                                .foregroundStyle(look.secondaryText)
                        }
                    }
                }

                // List label
                HStack(spacing: 4) {
                    if let marker = look.markerSize {
                        Circle().fill(look.markerColor).frame(width: marker, height: marker).widgetAccentable()
                    }
                    Text(s.emoji)
                        .font(.system(size: 13))
                    Text(s.name)
                        .font(look.font(12, weight: .semibold))
                        .lineLimit(1)
                }
            }
            // The ring, count, emoji and name are one sentence, not four fragments.
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(s.spokenSummary)
            .widgetURL(listURL(s))
        } else {
            WidgetEmptyStateView(look: look)
        }
    }
}

// MARK: - Medium Widget
//
// Header (emoji, name, progress text) · up to 4 [5] unchecked items · Native's accent line

struct MediumWidgetView: View {
    let entry: ClearlistEntry
    let look: WidgetLook

    var body: some View {
        if let s = entry.snapshot {
            let event = liveEvent(s, at: entry.date)
            // The countdown row takes one item row's place.
            let rows = look.isCompact ? 5 : 4
            let unchecked = Array(s.items.filter { !$0.isChecked }.prefix(event == nil ? rows : rows - 1))
            VStack(alignment: .leading, spacing: 0) {

                // ── Header ──────────────────────────────────────────────
                WidgetHeader(look: look, emoji: s.emoji, name: s.name, trailing: "\(s.checkedCount) of \(s.totalCount)",
                             emojiSize: 15, nameSize: look.pt(15, compact: 13), trailingSize: 12, spoken: s.spokenSummary)
                    .padding(.bottom, 6)

                if let event {
                    WidgetEventCountdown(look: look, eventDate: event, now: entry.date)
                        .padding(.bottom, 5)
                }

                WidgetHeaderRule(look: look).padding(.bottom, 5)

                // ── Item rows ────────────────────────────────────────────
                WidgetPanel(look: look) {
                    VStack(spacing: 0) {
                        ForEach(Array(unchecked.enumerated()), id: \.element.id) { index, item in
                            if index > 0 { WidgetRowSeparator(look: look) }
                            HStack(spacing: 6) {
                                if item.isPending == true {
                                    // Waiting for an admin's approval (OWNER REVIEW).
                                    Image(systemName: "clock").font(.system(size: 11)).foregroundStyle(look.pendingTint)
                                }
                                Text(item.emoji).font(.system(size: look.pt(15, compact: 13)))
                                Text(item.name)
                                    .font(look.font(look.pt(13, compact: 12)))
                                    .lineLimit(1)
                                Spacer()
                                if !item.quantityText.isEmpty {
                                    Text(item.quantityText)
                                        .font(look.font(look.pt(11, compact: 10)))
                                        .foregroundStyle(look.secondaryText)
                                }
                            }
                            .padding(.vertical, look.pt(2, compact: 1))
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel(item.quantityText.isEmpty ? "\(item.emoji) \(item.name)" : "\(item.emoji) \(item.name), \(item.quantityText)")
                            .accessibilityValue(item.isPending == true ? "Waiting for approval" : "")
                        }
                    }
                }

                Spacer(minLength: 4)

                // ── Accent line (Native) ─────────────────────────────────
                if let line = look.footLine {
                    line
                        .frame(height: 3)
                        .clipShape(Capsule())
                        .opacity(0.65)
                        .widgetAccentable()
                }
            }
            .widgetURL(listURL(s))
        } else {
            WidgetEmptyStateView(look: look)
        }
    }
}

// MARK: - Large Widget
//
// Header · up to 8 [12] unchecked items with interactive checkboxes · progress bar

struct LargeWidgetView: View {
    let entry: ClearlistEntry
    let look: WidgetLook

    var body: some View {
        if let s = entry.snapshot {
            let event = liveEvent(s, at: entry.date)
            let rows = look.isCompact ? 12 : 8
            let unchecked = Array(s.items.filter { !$0.isChecked }.prefix(event == nil ? rows : rows - 1))
            VStack(alignment: .leading, spacing: 0) {

                // ── Header ──────────────────────────────────────────────
                WidgetHeader(look: look, emoji: s.emoji, name: s.name, trailing: "\(s.checkedCount) of \(s.totalCount)",
                             emojiSize: 17, nameSize: look.pt(17, compact: 15), trailingSize: 13, spoken: s.spokenSummary)
                    .padding(.bottom, 8)

                if let event {
                    WidgetEventCountdown(look: look, eventDate: event, now: entry.date)
                        .padding(.bottom, 6)
                }

                WidgetHeaderRule(look: look).padding(.bottom, 6)

                // ── Interactive item rows ────────────────────────────────
                WidgetPanel(look: look) {
                    VStack(spacing: 0) {
                        ForEach(Array(unchecked.enumerated()), id: \.element.id) { index, item in
                            if index > 0 { WidgetRowSeparator(look: look) }
                            Button(intent: ToggleItemIntent(listID: s.id, itemID: item.id, isChecked: item.isChecked, accountScope: s.accountScope ?? "")) {
                                HStack(spacing: 8) {
                                    WidgetCheckbox(look: look,
                                                   state: item.isPending == true ? .pending : (s.allowsChanges ? .unticked : .refused),
                                                   size: look.pt(15, compact: 13))

                                    Text(item.emoji).font(.system(size: look.pt(14, compact: 12)))

                                    Text(item.name)
                                        .font(look.font(look.pt(14, compact: 13)))
                                        .lineLimit(1)

                                    Spacer()

                                    if !item.quantityText.isEmpty {
                                        Text(item.quantityText)
                                            .font(look.font(look.pt(12, compact: 11)))
                                            .foregroundStyle(look.secondaryText)
                                    }
                                }
                                .padding(.vertical, look.pt(4, compact: 1.5))
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(item.quantityText.isEmpty ? "\(item.emoji) \(item.name)" : "\(item.emoji) \(item.name), \(item.quantityText)")
                            .accessibilityHint(item.isPending == true ? "Waiting for approval" : "Collects it")
                            .disabled(!s.allowsChanges || item.isPending == true)
                        }
                    }
                }

                Spacer(minLength: 6)

                // ── Progress bar ────────────────────────────────────────
                WidgetProgressBar(look: look, progress: s.progress)
            }
            .widgetURL(listURL(s))
        } else {
            WidgetEmptyStateView(look: look)
        }
    }
}

// MARK: - Event Countdown

/// The list's event: "2 days, 14 hours" far out, a ticking timer in its final
/// day, then "It's time!". The provider adds timeline entries at each change.
private struct WidgetEventCountdown: View {
    let look: WidgetLook
    let eventDate: Date
    let now: Date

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
        .font(look.font(12, weight: .semibold))
        .foregroundStyle(look.accentText)
        .widgetAccentable()
        .lineLimit(1)
    }
}

// MARK: - Empty State

private struct WidgetEmptyStateView: View {
    let look: WidgetLook

    var body: some View {
        VStack(spacing: 8) {
            Image(systemName: "checklist")
                .font(.system(size: 30))
                .foregroundStyle(look.secondaryText)
            Text("Open ClearList to sync lists")
                .font(look.font(12))
                .foregroundStyle(look.secondaryText)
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

/// The budget ring goes orange near the limit and red once spend passes it; nil keeps the style's own colour.
private func budgetColor(_ s: WidgetListSnapshot) -> Color? {
    guard let ratio = s.budgetUsageRatio else { return nil }
    if ratio >= 1 { return .red }
    if ratio >= 0.8 { return .orange }
    return nil
}

// MARK: - Previews

private extension ClearlistEntry {
    static func sample(_ style: WidgetStyleChoice) -> ClearlistEntry {
        ClearlistEntry(date: .now, snapshot: .sampleData, style: style, appStyleRaw: nil)
    }
}

#Preview("Native small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native) }
#Preview("Native medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native) }
#Preview("Native large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.native) }

#Preview("Ledger small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.ledger) }
#Preview("Ledger medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.ledger) }
#Preview("Ledger large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.ledger) }

#Preview("Tint small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.tint) }
#Preview("Tint medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.tint) }
#Preview("Tint large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.tint) }

#Preview("Soft small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.soft) }
#Preview("Soft medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.soft) }
#Preview("Soft large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.soft) }

#Preview("Compact small", as: .systemSmall) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.compact) }
#Preview("Compact medium", as: .systemMedium) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.compact) }
#Preview("Compact large", as: .systemLarge) { ClearlistWidget() } timeline: { ClearlistEntry.sample(.compact) }
