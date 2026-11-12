//
//  ViewsComponentsBillLineRow.swift
//  Clearlist
//
//  A claimable line of a bill (holiday plan M7, docs/plans/designs/M7-bills.md §5.5, §5.7): the title and
//  total, who has what, and what nobody has. One tap claims one more (up to the next whole unit, then back
//  to none); a long press offers Claim All, Claim Part, Share Among, Unclaim and the managers' edits. To
//  VoiceOver the row is one adjustable element with the same actions by name.
//

import SwiftUI

struct BillLineRow: View {
    /// What the row says; the screen works these out from the bill (`BillText`).
    struct Content {
        var title: String
        var total: String
        /// "You 2 · Sam 1", empty when nobody has any.
        var claimers: String
        /// "½ unclaimed", nil when it is all claimed.
        var unclaimed: String?
        /// VoiceOver's label, value and the line's name for the identifier.
        var accessibilityLabel: String
        var accessibilityValue: String
        var identifier: String
    }

    /// What the row can do; nil leaves the action out of the menu.
    struct Actions {
        var tap: () -> Void
        var claimAll: () -> Void
        var claimPart: (Int64) -> Void
        var unclaim: (() -> Void)?
        var shareAmong: (() -> Void)?
        var edit: (() -> Void)?
        var delete: (() -> Void)?
        /// VoiceOver's increment and decrement.
        var increment: () -> Void
        var decrement: () -> Void
    }

    let content: Content
    /// False on a closed bill: the row only reads.
    let isInteractive: Bool
    /// Open bill, parts left: the highlight and the orange note.
    let highlightsUnclaimed: Bool
    let actions: Actions

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        if isInteractive {
            Button(action: actions.tap) { row }
                .buttonStyle(.plain)
                .contextMenu { menu }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(content.accessibilityLabel)
                .accessibilityValue(content.accessibilityValue)
                .accessibilityHint("Double-tap to claim one more.")
                .accessibilityAddTraits(.isButton)
                .accessibilityIdentifier(content.identifier)
                .accessibilityAdjustableAction { direction in
                    switch direction {
                    case .increment: actions.increment()
                    case .decrement: actions.decrement()
                    @unknown default: break
                    }
                }
                .accessibilityAction(named: "Claim One More", actions.tap)
                .accessibilityAction(named: "Claim All", actions.claimAll)
                .modifier(OptionalAction(name: "Unclaim", action: actions.unclaim))
                .modifier(OptionalAction(name: "Share Among…", action: actions.shareAmong))
        } else {
            row
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(content.accessibilityLabel)
                .accessibilityValue(content.accessibilityValue)
                .accessibilityIdentifier(content.identifier)
        }
    }

    private var row: some View {
        let theme = Theme.current
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6))
            : AnyLayout(HStackLayout(alignment: .top, spacing: 12))
        return layout {
            VStack(alignment: .leading, spacing: 4) {
                Text(content.title)
                    .font(.app(.body))
                    .foregroundStyle(theme.text)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
                if !content.claimers.isEmpty {
                    Text(content.claimers)
                        .font(.app(.subheadline))
                        .foregroundStyle(theme.textSecondary)
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if let unclaimed = content.unclaimed {
                    Text(unclaimed)
                        .font(.app(.subheadline, weight: .semibold))
                        .foregroundStyle(Color.warningText)
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            if !typeSize.isAccessibilitySize { Spacer(minLength: 8) }
            Text(content.total)
                .font(.app(.body, weight: .semibold))
                .foregroundStyle(theme.text)
                .monospacedDigit()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.vertical, 12)
        .padding(.horizontal, 16)
        .background(
            ZStack {
                RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous).fill(theme.surface)
                if highlightsUnclaimed {
                    RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous).fill(Color.orange.opacity(0.12))
                }
            }
        )
        .overlay(alignment: .leading) {
            if highlightsUnclaimed {
                Rectangle().fill(Color.orange).frame(width: 3)
                    .clipShape(RoundedRectangle(cornerRadius: 1.5))
                    .padding(.vertical, 6)
            }
        }
        .contentShape(Rectangle())
    }

    @ViewBuilder private var menu: some View {
        Button { actions.claimAll() } label: { Label("Claim All", systemImage: "checkmark.circle") }
        Menu {
            Button("Half") { actions.claimPart(2) }
            Button("A Third") { actions.claimPart(3) }
            Button("A Quarter") { actions.claimPart(4) }
        } label: {
            Label("Claim Part", systemImage: "chart.pie")
        }
        if let shareAmong = actions.shareAmong {
            Button(action: shareAmong) { Label("Share Among…", systemImage: "person.2") }
        }
        if let unclaim = actions.unclaim {
            Button(action: unclaim) { Label("Unclaim", systemImage: "xmark.circle") }
        }
        if let edit = actions.edit {
            Button(action: edit) { Label("Edit Line", systemImage: "pencil") }
        }
        if let delete = actions.delete {
            Button(role: .destructive, action: delete) { Label("Delete Line", systemImage: "trash") }
        }
    }
}

/// A VoiceOver action by name, left out when there is nothing to do.
private struct OptionalAction: ViewModifier {
    let name: LocalizedStringKey
    let action: (() -> Void)?

    func body(content: Content) -> some View {
        if let action {
            content.accessibilityAction(named: name, action)
        } else {
            content
        }
    }
}
