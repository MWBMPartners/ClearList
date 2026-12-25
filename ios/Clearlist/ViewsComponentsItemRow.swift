//
//  ItemRow.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI

// MARK: - Item Row

/// One item on a list: the checkbox first, then its picture (`ItemPicture`) and
/// its name, with a second line only when there's something to say (whose it is, a recipe, a
/// due date or note, who collected it). Sizes and the checkbox's shape follow
/// the style; Compact puts who added it and when at the trailing edge.
struct ItemRow<AssignControl: View>: View {
    let item: ListItem
    /// A shared list names who added each item.
    var isShared: Bool = false
    /// True when this item was just added by a collaborator — triggers a glow pulse on appear.
    var isNewFromCollaborator: Bool = false
    /// Who's getting it; the user's own items are highlighted.
    var assignee: AssignablePerson? = nil
    /// The details the person chose to see on this list's rows (V2 A12).
    var detailLine: String? = nil
    /// The "who's getting this" button, beside the checkbox.
    @ViewBuilder var assignControl: AssignControl
    /// Opens the item's link; nil hides the link chip.
    var onOpenLink: ((URL) -> Void)? = nil
    let onToggle: () -> Void

    private var isMine: Bool { assignee?.isMe == true && !item.isChecked && !item.isCrossedOut }

    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    /// At the largest text the amount goes under the name, which needs the row's width.
    @Environment(\.dynamicTypeSize) private var typeSize

    /// A crossed-out row fades (0.45, or 0.7 under Increase Contrast / Reduce
    /// Transparency); the strike carries the meaning. The checkbox and assign
    /// control stay opaque: they're live controls.
    private var fade: Double { RowFade.opacity(for: item, highContrast: reduceTransparency || contrast == .increased) }

    @State private var glowOpacity: Double = 0

    var body: some View {
        let theme = Theme.current
        let colors = theme.listColors(item.list?.accentColorHex ?? "#8E8E93")
        let base = colors.base
        let compact = theme.style == .compact
        let name = nameFont(theme)
        HStack(spacing: compact ? 10 : 12) {
            CheckboxButton(itemName: item.name, isChecked: item.isChecked, color: base, isPending: item.isTickPending,
                           onToggle: onToggle)
                .accessibilityIdentifier("item-toggle-\(item.name)")

            if let picture = ItemPicture.shown(for: item) {
                ItemPictureView(picture, size: compact ? 24 : 30)
                    .opacity(item.isChecked ? 0.45 : fade)
            }

            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 5) {
                    Text(item.name)
                        .appFont(size: name.size, weight: name.weight)
                        .foregroundStyle(item.isChecked ? theme.textSecondary : theme.text)
                        .strikethrough(item.isChecked || item.isCrossedOut,
                                       color: item.isCrossedOut ? theme.text : theme.textSecondary)
                        .opacity(fade)
                        .lineLimit(2)
                    if item.photoData != nil {
                        Image(systemName: "camera.fill")
                            .appFont(size: 11)
                            .foregroundStyle(theme.textTertiary)
                            .opacity(fade)
                            .accessibilityLabel("Has a photo")
                    }
                }
                .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
                secondLine(theme, colors.ink)
                    // The name carries the fade; "Crossed out by Sam" stays readable (faded, it was 1.7:1).
                    .opacity(crossedOutText == nil ? fade : 1)
                if let detailLine {
                    Text(detailLine)
                        .appFont(size: 12, weight: .medium)
                        .foregroundStyle(theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .opacity(fade)
                        .accessibilityIdentifier("item-details-\(item.name)")
                }
                if typeSize.isAccessibilitySize { quantity(theme) }
            }

            Spacer(minLength: 6)

            if compact, let meta = compactMeta {
                Text(meta)
                    .appNumberFont(size: 12)
                    .foregroundStyle(theme.textTertiary)
                    .lineLimit(1)
                    .opacity(fade)
            }

            // ── Link ──────────────────────────────────────────────────
            if let onOpenLink, let link = item.link, let url = LinkURL.openURL(link),
               let host = LinkURL.displayHost(link) {
                LinkChip(link: link, host: host, itemName: item.name, isChecked: item.isChecked) { onOpenLink(url) }
                    .opacity(fade)
            }

            if !typeSize.isAccessibilitySize { quantity(theme) }

            assignControl
        }
        .frame(minHeight: rowHeight(theme))
        .padding(.vertical, 2)
        .background {
            // The user's own items carry a wash and a bar in the list colour.
            if isMine {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(base.opacity(0.1))
                    .padding(.horizontal, -8)
            }
            // Collaborator pulse glow — fades out over 1 second
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(base.opacity(glowOpacity))
                .padding(.horizontal, -8)
        }
        .overlay(alignment: .leading) {
            if isMine {
                Capsule().fill(base).frame(width: 3).padding(.vertical, 6).offset(x: -8)
            }
        }
        .animation(.easeInOut(duration: 0.2), value: item.isChecked)
        .animation(.easeInOut(duration: 0.2), value: item.isCrossedOut)
        .onAppear {
            guard isNewFromCollaborator else { return }
            glowOpacity = 0.22
            withAnimation(.easeOut(duration: 1.0).delay(0.15)) {
                glowOpacity = 0
            }
        }
    }

    /// How much to get, in a capsule; it grows with Dynamic Type, as the name does.
    @ViewBuilder private func quantity(_ theme: Theme) -> some View {
        let text = item.quantityText
        if !text.isEmpty {
            Group {
                if theme.style == .compact {
                    Text(text).appNumberFont(size: 12, weight: .medium)
                } else {
                    Text(text).appFont(size: 13, weight: .medium)
                }
            }
            .foregroundStyle(theme.textSecondary)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(theme.field, in: Capsule())
            .opacity(fade)
        }
    }

    /// The name's size and weight in the style; it grows with Dynamic Type (`appFont`).
    private func nameFont(_ theme: Theme) -> (size: CGFloat, weight: Font.Weight) {
        switch theme.style {
        case .compact: return (15, .medium)
        case .soft: return (16, .regular)
        default: return (17, .regular)
        }
    }

    private func rowHeight(_ theme: Theme) -> CGFloat {
        switch theme.style {
        case .native: return 48
        case .ledger: return 52
        case .tint, .soft: return 50
        case .compact: return 44
        }
    }

    /// Compact's trailing meta on a shared list: who added it, and how long ago.
    private var compactMeta: String? {
        guard isShared, !item.isChecked else { return nil }
        let who = item.addedBy?.trimmingCharacters(in: .whitespacesAndNewlines).first.map { "\($0) · " } ?? ""
        return who + Self.shortAge(item.createdAt)
    }

    /// "Waiting for approval · Sam" (the name only when one is known).
    static func pendingText(by name: String?) -> String {
        guard let name = name?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else { return "Waiting for approval" }
        return "Waiting for approval · \(name)"
    }

    /// "51m", "3h", "2d", "5w".
    static func shortAge(_ date: Date, now: Date = .now) -> String {
        let minutes = max(0, Int(now.timeIntervalSince(date) / 60))
        switch minutes {
        case ..<60: return "\(max(1, minutes))m"
        case ..<(60 * 24): return "\(minutes / 60)h"
        case ..<(60 * 24 * 7): return "\(minutes / (60 * 24))d"
        default: return "\(minutes / (60 * 24 * 7))w"
        }
    }

    // MARK: Second line

    /// "Crossed out by Sam" on a crossed-out row that knows who.
    private var crossedOutText: String? {
        ItemAttribution.crossedOutText(by: item.isCrossedOut ? item.crossedOutBy : nil)
    }

    /// Whose it is, a recipe, a due date or note, who collected it; on a
    /// shared list (outside Compact) who added it. Nothing otherwise. `ink`
    /// is the list's colour as text, for "Yours".
    @ViewBuilder
    private func secondLine(_ theme: Theme, _ ink: Color) -> some View {
        let note = item.notes?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if item.isTickPending {
            // A tick that waits for an admin (docs/groups/DESIGN.md D33). OWNER REVIEW.
            Label(ItemRow.pendingText(by: item.tickPendingName), systemImage: "clock")
                .appFont(size: 12, weight: .medium)
                .foregroundStyle(theme.textSecondary)
                .lineLimit(1)
                .accessibilityIdentifier("item-pending-\(item.name)")
        } else if let text = crossedOutText {
            Text(text)
                .appFont(size: 12)
                .foregroundStyle(theme.textSecondary)
                .lineLimit(1)
        } else if let assignee, !item.isChecked {
            HStack(spacing: 4) {
                PersonAvatar(person: assignee, size: 14)
                Text(assignee.isMe ? "Yours" : assignee.name)
                    .lineLimit(1)
                if let due = item.dueDate {
                    Text("· \(DueText.text(due))")
                        .foregroundStyle(due < .now ? Color.warningText : theme.textSecondary)
                        .lineLimit(1)
                }
            }
            .appFont(size: 12, weight: assignee.isMe ? .semibold : .regular)
            .foregroundStyle(assignee.isMe ? ink : theme.textSecondary)
        } else if !item.isChecked, item.dueDate != nil || !note.isEmpty {
            HStack(spacing: 4) {
                if let due = item.dueDate {
                    Label(DueText.text(due), systemImage: "clock")
                        .foregroundStyle(due < .now ? Color.warningText : theme.textSecondary)
                }
                if !note.isEmpty {
                    Text((item.dueDate == nil ? "" : "· ") + "💬 " + note)
                        .foregroundStyle(theme.textSecondary)
                }
            }
            .appFont(size: 12)
            .lineLimit(2)
        } else if !item.isChecked, let recipe = item.recipeSource {
            Label(recipe, systemImage: "fork.knife")
                .appFont(size: 12)
                .foregroundStyle(theme.textSecondary)
                .lineLimit(1)
        } else if item.isChecked, let checkedBy = item.checkedBy {
            Text("Collected by \(checkedBy)")
                .appFont(size: 12)
                .foregroundStyle(theme.textTertiary)
                .lineLimit(1)
        } else if isShared, !item.isChecked, theme.style != .compact {
            Text(ItemAttribution.addedText(relative: item.createdAt.relativeFormatted, addedBy: item.addedBy, isShared: isShared))
                .appFont(size: 12)
                .foregroundStyle(theme.textTertiary)
                .lineLimit(1)
        }
    }
}

extension ItemRow where AssignControl == EmptyView {
    init(item: ListItem, isShared: Bool = false, isNewFromCollaborator: Bool = false,
         onOpenLink: ((URL) -> Void)? = nil, onToggle: @escaping () -> Void) {
        self.init(item: item, isShared: isShared,
                  isNewFromCollaborator: isNewFromCollaborator, assignControl: { EmptyView() },
                  onOpenLink: onOpenLink, onToggle: onToggle)
    }
}

// MARK: - Link Chip

/// The item's link as a capsule: its site's icon when a cached preview has one,
/// else a link glyph, then the host. A button nested in the row's, like the
/// checkbox. Rows never touch the network for the icon.
struct LinkChip: View {
    let link: String
    let host: String
    let itemName: String
    let isChecked: Bool
    let onOpen: () -> Void

    var body: some View {
        let theme = Theme.current
        Button(action: onOpen) {
            HStack(spacing: 4) {
                icon
                Text(host)
                    .appFont(size: 12, weight: .medium)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }
            .foregroundStyle(theme.textSecondary)
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(theme.field, in: Capsule())
            .frame(maxWidth: 140)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .opacity(isChecked ? 0.45 : 1)
        .accessibilityLabel("Open \(host)")
        .accessibilityIdentifier("item-link-\(itemName)")
    }

    @ViewBuilder
    private var icon: some View {
        #if canImport(UIKit)
        if let image = LinkPreviews.shared.iconImage(for: link) {
            Image(uiImage: image)
                .resizable()
                .frame(width: 14, height: 14)
                .clipShape(RoundedRectangle(cornerRadius: 3, style: .continuous))
        } else {
            Image(systemName: "link").appFont(size: 10, weight: .semibold)
        }
        #else
        Image(systemName: "link").appFont(size: 10, weight: .semibold)
        #endif
    }
}

/// "Due today, 18:00", "Due tomorrow, 09:00", "Due Thu, 18:00", "Due 25 Oct",
/// or "Overdue · Thu, 18:00".
enum DueText {
    static func text(_ due: Date, now: Date = .now, calendar: Calendar = .current, locale: Locale = .current) -> String {
        let style = Date.FormatStyle(locale: locale, calendar: calendar, timeZone: calendar.timeZone)
        let time = due.formatted(style.hour().minute())
        let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: now), to: calendar.startOfDay(for: due)).day ?? 0
        let day: String
        switch days {
        case 0: day = "today, \(time)"
        case 1: day = "tomorrow, \(time)"
        case 2...6: day = "\(due.formatted(style.weekday(.abbreviated))), \(time)"
        case -6 ... -1: day = "\(due.formatted(style.weekday(.abbreviated))), \(time)"
        default: day = due.formatted(style.day().month(.abbreviated))
        }
        return due < now ? "Overdue · \(day)" : "Due \(day)"
    }
}

// MARK: - Checkbox Button

/// The tick box in the style's shape: a circle (Native, Tint, Soft), a square
/// (Ledger, in its ink), a rounded square (Compact).
struct CheckboxButton: View {
    /// What VoiceOver announces the checkbox as: "Milk, Not collected, Button".
    let itemName: String
    let isChecked: Bool
    let color: Color
    /// A tick waiting for an admin: a dashed ring with a clock, never the check.
    var isPending = false
    let onToggle: () -> Void

    @State private var bouncing      = false
    @State private var showConfetti  = false

    var body: some View {
        let theme = Theme.current
        let size: CGFloat = theme.style == .compact || theme.style == .ledger ? 20 : 22
        let radius: CGFloat = switch theme.style {
        case .ledger: 2
        case .compact: 5
        default: size / 2
        }
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        Button {
            bouncing = true
            #if canImport(UIKit)
            HapticFeedback.impact(isChecked ? .light : .medium)
            #endif
            onToggle()
            if !isChecked {
                showConfetti = true
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
                    showConfetti = false
                }
            }
        } label: {
            ZStack {
                shape
                    .strokeBorder(isChecked || isPending ? color : theme.textTertiary.opacity(theme.style == .ledger ? 1 : 0.55),
                                  style: StrokeStyle(lineWidth: theme.style == .ledger ? 1.5 : 1.6,
                                                     dash: isPending ? [3, 2.5] : []))
                    .frame(width: size, height: size)
                if isPending {
                    Image(systemName: "clock")
                        .font(.app(size: size * 0.5, weight: .semibold))
                        .foregroundStyle(color)
                        .accessibilityHidden(true)
                }

                if isChecked {
                    shape
                        .fill(color)
                        .frame(width: size, height: size)
                        .transition(.scale.combined(with: .opacity))

                    Image(systemName: "checkmark")
                        .font(.app(size: size * 0.5, weight: .bold))
                        .foregroundStyle(theme.style == .ledger ? theme.onCTA : .white)
                        .transition(.scale.combined(with: .opacity))
                }

                if showConfetti {
                    ConfettiView(color: color)
                }
            }
            .scaleEffect(bouncing ? 1.2 : 1.0)
            .animation(.spring(response: 0.28, dampingFraction: 0.45), value: bouncing)
            .animation(.spring(response: 0.3, dampingFraction: 0.6), value: isChecked)
            .onChange(of: bouncing) {
                if bouncing {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.14) {
                        bouncing = false
                    }
                }
            }
            // The whole box (and around it) ticks: an outlined shape alone only
            // takes taps on its outline, so a tap in its middle opened the item.
            .frame(width: 32, height: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(itemName)
        .accessibilityValue(isChecked ? "Collected" : (isPending ? "Waiting for approval" : "Not collected"))
        .accessibilityHint(isChecked ? "Double-tap to uncollect" : "Double-tap to collect")
    }
}

// MARK: - Confetti View

/// A one-shot burst of dots in `color`; insert it to fire, remove it after.
struct ConfettiView: View {
    let color: Color
    @State private var progress: CGFloat = 0

    var body: some View {
        ZStack {
            ForEach(0..<5, id: \.self) { i in
                let angle = Double(i) * 72 * .pi / 180
                Circle()
                    .fill(color.opacity(0.85))
                    .frame(width: 5, height: 5)
                    .offset(
                        x: progress * 22 * CGFloat(cos(angle)),
                        y: progress * 22 * CGFloat(sin(angle))
                    )
                    .opacity(Double(1 - progress))
                    .scaleEffect(1 - progress * 0.4)
            }
        }
        .onAppear {
            withAnimation(.easeOut(duration: 0.38)) { progress = 1 }
        }
    }
}

// MARK: - Preview

#Preview("Item Rows") {
    VStack(spacing: 8) {
        ItemRow(
            item: ListItem(name: "Broccoli", emoji: "🥦", category: .produce),
            onToggle: {}
        )
        ItemRow(
            item: ListItem(name: "Cheddar Cheese", emoji: "🧀", quantity: 2, unit: "each",
                           category: .dairy, isChecked: true),
            onToggle: {}
        )
        ItemRow(
            item: ListItem(name: "Orange Juice", emoji: "🧃", quantity: 1.5, unit: "L",
                           category: .beverages),
            onToggle: {}
        )
    }
    .padding()
    .background(Theme.current.field)
}
