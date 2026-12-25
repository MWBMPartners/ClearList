//
//  WidgetSections.swift
//  ClearlistWidget
//
//  The parts the Today, Group, Chores and Inbox widgets share beyond WidgetComponents.swift: a section label, a list
//  row that opens its list, the Now and Next words, and the empty line (docs/widgets/DESIGN.md §5.2 to §5.5). Each takes
//  a `WidgetLook`; none of them knows which widget it sits in.
//

import WidgetKit
import SwiftUI

// MARK: - Section label

/// "Next", "Due", "Yours", "Shopping", "To Approve": the small label over a block of rows. OWNER REVIEW: the words
/// come from the widgets that use it.
struct WidgetSectionLabel: View {
    let look: WidgetLook
    let text: String

    var body: some View {
        Text(text)
            .font(look.font(look.pt(11, compact: 10), weight: .semibold))
            .foregroundStyle(look.secondaryText)
            .textCase(look.style == .ledger ? .uppercase : nil)
            .lineLimit(1)
            .accessibilityAddTraits(.isHeader)
    }
}

// MARK: - Empty line

/// A centred line for a widget with nothing to show.
struct WidgetEmptyLine: View {
    let look: WidgetLook
    let text: String
    var symbol: String? = nil

    var body: some View {
        VStack(spacing: 6) {
            if let symbol {
                Image(systemName: symbol).font(.system(size: 24)).foregroundStyle(look.secondaryText)
            }
            Text(text)
                .font(look.font(12))
                .foregroundStyle(look.secondaryText)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

// MARK: - Now and Next words

/// "Leave in 12:00", "Time to leave", "Starts in 1:05:00" or "Starting now", counting from the entry's own date so
/// a timeline entry shows its phase at its time (the Now and Next widget does the same).
struct WidgetPhaseText: View {
    let plan: NowNextEntry
    let date: Date

    var body: some View {
        let phase = NowNextPhase(start: plan.start, leaveBy: plan.leaveBy, now: date)
        if let to = phase.countdownTo {
            Text("\(phase.words)\(Text(timerInterval: date...to, pauseTime: to, countsDown: true).monospacedDigit())")
        } else {
            Text(phase.words)
        }
    }
}

// MARK: - A list row

/// An item's emoji at `size`, or its drawing, a little larger as in the app.
struct WidgetItemPicture: View {
    let item: WidgetItemSnapshot
    let look: WidgetLook
    let size: CGFloat

    var body: some View {
        if item.emoji.isEmpty, let icon = item.drawing.flatMap(ItemIcon.init) {
            ItemIconView(icon: icon, ink: item.isChecked ? look.tickedText : look.text, size: size * 1.3)
        } else {
            Text(item.emoji).font(.system(size: size))
        }
    }
}

/// A shopping or group row: a list's marker, emoji, name and "5 left". The row is a link to its list.
struct WidgetListLinkRow: View {
    let look: WidgetLook
    let emoji: String
    let name: String
    let accentColorHex: String
    let left: Int
    let url: URL
    var hide: Bool = false
    /// A mini ring (Group) of this progress, before the count; nil for none.
    var progress: Double? = nil

    var body: some View {
        Link(destination: url) {
            HStack(spacing: 6) {
                if let marker = look.markerSize {
                    Circle().fill(ListColors(hex: accentColorHex, style: look.style).base).frame(width: marker, height: marker)
                }
                Text(emoji).font(.system(size: look.pt(14, compact: 12))).privacySensitive(hide)
                Text(name)
                    .font(look.font(look.pt(13, compact: 12)))
                    .foregroundStyle(look.text)
                    .lineLimit(1)
                    .privacySensitive(hide)
                Spacer(minLength: 4)
                if let progress {
                    WidgetRing(look: look, progress: progress, diameter: 14, lineWidth: look.style == .ledger ? 1 : 2) { EmptyView() }
                }
                Text(ListWidgetModel.leftText(left))
                    .font(look.countFont(look.pt(12, compact: 11)))
                    .foregroundStyle(look.secondaryText)
                    .lineLimit(1)
            }
            .padding(.vertical, look.pt(3, compact: 1.5))
            .contentShape(Rectangle())
        }
        .accessibilityLabel("\(emoji) \(name), \(ListWidgetModel.leftText(left))")
    }
}

/// `clearlist://list?id=`: opens a list (the one `WidgetListSnapshot.deepLink` builds).
func widgetListURL(_ id: String) -> URL {
    URL(string: "clearlist://list?id=\(id)") ?? URL(string: "clearlist://")!
}
