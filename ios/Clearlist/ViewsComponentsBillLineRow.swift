//
//  ViewsComponentsBillLineRow.swift
//  Clearlist
//
//  A claimable line of a bill (holiday plan M7, docs/plans/designs/M7-bills.md §5.5, §5.7): the title and
//  total, who has what, and what nobody has. One tap claims one more (up to the next whole unit, then back
//  to none); a long press offers Claim All, Claim Part, Share Among, Unclaim and the managers' edits. To
//  VoiceOver the row is one adjustable element with the same actions by name. "I didn't have any" (M9.10,
//  docs/plans/designs/M9d-grocery-splits-optout-price.md §2.5) adds a caption, the one-tap None capsule, a
//  menu entry and a VoiceOver action.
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
        /// "Didn't have any: Jo, You" or "Nobody had this" (M9.10), nil when nobody said so.
        var hadNone: String?
        /// `hadNone` is the warning "Nobody had this".
        var hadNoneIsWarning = false
        /// The None control for the person claiming (nil when not offered).
        var noneToggle: NoneToggle?
        /// VoiceOver's label, value and the line's name for the identifier.
        var accessibilityLabel: String
        var accessibilityValue: String
        var identifier: String
    }

    /// "I didn't have any" for the person claiming (M9.10).
    struct NoneToggle: Equatable {
        var isOn: Bool
        /// The capsule shows only with parts left or a mark to undo; the menu and VoiceOver entry always.
        var showsCapsule: Bool
        /// The menu entry and VoiceOver action: "I Didn't Have Any", "Jo Didn't Have Any", "Undo Didn't Have Any".
        var label: String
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
        /// Toggles "I didn't have any" for the person claiming; nil leaves it out.
        var toggleNone: (() -> Void)?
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
                .modifier(OptionalAction(name: noneActionName, action: noneAction))
                .overlayPreferenceValue(NoneSpaceKey.self) { anchor in
                    GeometryReader { geometry in
                        if let anchor {
                            let frame = geometry[anchor]
                            noneCapsule
                                .frame(width: frame.width, height: frame.height)
                                .position(x: frame.midX, y: frame.midY)
                        }
                    }
                }
        } else {
            row
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(content.accessibilityLabel)
                .accessibilityValue(content.accessibilityValue)
                .accessibilityIdentifier(content.identifier)
        }
    }

    private var noneAction: (() -> Void)? { content.noneToggle == nil ? nil : actions.toggleNone }
    private var noneActionName: LocalizedStringKey { LocalizedStringKey(content.noneToggle?.label ?? "") }

    /// The capsule, drawn by `noneCapsule` over the row and reserved in it (`noneSpace`) so the layout
    /// leaves room. It sits outside the row's single VoiceOver element: the row reaches the same toggle
    /// through its named action, and the capsule is its own element for taps.
    private func noneLabelView(isOn: Bool) -> some View {
        let theme = Theme.current
        return Label("None", systemImage: isOn ? "checkmark" : "minus.circle")
            .font(.app(.footnote, weight: .semibold))
            .foregroundStyle(isOn ? theme.text : theme.textSecondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(isOn ? theme.field : Color.clear, in: Capsule())
            .overlay(Capsule().strokeBorder(isOn ? Color.clear : theme.separator, lineWidth: 1))
    }

    @ViewBuilder private var noneCapsule: some View {
        if let toggle = content.noneToggle, toggle.showsCapsule, let toggleNone = actions.toggleNone {
            Button(action: toggleNone) {
                noneLabelView(isOn: toggle.isOn)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(toggle.label)
            // Voice Control goes by what's on screen: "Tap None" reaches the capsule as well as its spoken label.
            .accessibilityInputLabels([toggle.label, "None"])
            .accessibilityAddTraits(toggle.isOn ? .isSelected : [])
            .accessibilityIdentifier(toggle.identifier)
        }
    }

    /// Room for the capsule under the total (invisible; the real one is `noneCapsule`, placed over it).
    @ViewBuilder private var noneSpace: some View {
        if let toggle = content.noneToggle, toggle.showsCapsule, isInteractive, actions.toggleNone != nil {
            noneLabelView(isOn: toggle.isOn)
                .frame(minWidth: 44, minHeight: 44)
                .opacity(0)
                .accessibilityHidden(true)
                .anchorPreference(key: NoneSpaceKey.self, value: .bounds) { $0 }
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
                if let hadNone = content.hadNone {
                    Text(hadNone)
                        .font(.app(.subheadline, weight: content.hadNoneIsWarning ? .semibold : .regular))
                        .foregroundStyle(content.hadNoneIsWarning ? Color.warningText : theme.textSecondary)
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
            VStack(alignment: typeSize.isAccessibilitySize ? .leading : .trailing, spacing: 0) {
                Text(content.total)
                    .font(.app(.body, weight: .semibold))
                    .foregroundStyle(theme.text)
                    .monospacedDigit()
                noneSpace
            }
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
        if let toggle = content.noneToggle, let toggleNone = actions.toggleNone {
            Button(action: toggleNone) {
                Label(toggle.label, systemImage: toggle.isOn ? "arrow.uturn.backward" : "minus.circle")
            }
        }
        if let shareAmong = actions.shareAmong {
            Button(action: shareAmong) { Label("Share Among…", systemImage: "person.2") }
        }
        if let unclaim = actions.unclaim {
            Button(action: unclaim) { Label("Unclaim", systemImage: "xmark.circle") }
        }
        if let edit = actions.edit {
            Button(action: edit) { Label("Edit Line…", systemImage: "pencil") }
        }
        // Destructive, so last, in a section of its own.
        if let delete = actions.delete {
            Section {
                Button(role: .destructive, action: delete) { Label("Delete Line", systemImage: "trash") }
            }
        }
    }
}

/// Where the None capsule's reserved space is in the row, so the real capsule can sit over it.
private struct NoneSpaceKey: PreferenceKey {
    static var defaultValue: Anchor<CGRect>? { nil }
    static func reduce(value: inout Anchor<CGRect>?, nextValue: () -> Anchor<CGRect>?) { value = value ?? nextValue() }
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
