//
//  ItemRow.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI

// MARK: - Item Row

struct ItemRow<AssignControl: View>: View {
    let item: ListItem
    let accentColor: Color
    /// A shared list names who added each item.
    var isShared: Bool = false
    /// True when this item was just added by a collaborator — triggers a glow pulse on appear.
    var isNewFromCollaborator: Bool = false
    /// Who's getting it; the user's own items are highlighted.
    var assignee: AssignablePerson? = nil
    /// The "who's getting this" button, beside the checkbox.
    @ViewBuilder var assignControl: AssignControl
    let onToggle: () -> Void

    private var isMine: Bool { assignee?.isMe == true && !item.isChecked }

    @State private var glowOpacity: Double = 0

    var body: some View {
        let quantityText = item.quantityText
        HStack(spacing: 12) {

            // ── Emoji ──────────────────────────────────────────────────
            Text(item.emoji)
                .font(.system(size: 32))
                .frame(width: 44)
                .opacity(item.isChecked ? 0.45 : 1)
                .overlay(alignment: .bottomTrailing) {
                    if item.photoData != nil {
                        Image(systemName: "camera.fill")
                            .font(.system(size: 8, weight: .bold))
                            .foregroundStyle(.secondary)
                            .padding(3)
                            .background(Color.systemBackground, in: Circle())
                            .offset(x: 2, y: 2)
                    }
                }

            // ── Name + attribution / category ──────────────────────────
            VStack(alignment: .leading, spacing: 2) {
                Text(item.name)
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(item.isChecked ? .secondary : .primary)
                    .strikethrough(item.isChecked, color: .secondary)
                    .lineLimit(1)

                subtitleText

                if !item.isChecked {
                    detailLine
                }
            }

            Spacer()

            // ── Quantity badge ─────────────────────────────────────────
            if !quantityText.isEmpty {
                Text(quantityText)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(Color.secondarySystemBackground, in: Capsule())
            }

            assignControl

            // ── Checkbox ───────────────────────────────────────────────
            CheckboxButton(itemName: item.name, isChecked: item.isChecked, color: accentColor, onToggle: onToggle)
                .accessibilityIdentifier("item-toggle-\(item.name)")
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .background {
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(Color.systemBackground)
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(isMine ? accentColor.opacity(0.12) : item.category.color.opacity(item.isChecked ? 0.02 : 0.05))
            // Collaborator pulse glow — fades out over 1 second
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(accentColor.opacity(glowOpacity))
        }
        .overlay(alignment: .leading) {
            // The user's own items carry a bar in the list colour.
            if isMine {
                UnevenRoundedRectangle(topLeadingRadius: 12, bottomLeadingRadius: 12, style: .continuous)
                    .fill(accentColor)
                    .frame(width: 4)
            }
        }
        .animation(.easeInOut(duration: 0.2), value: item.isChecked)
        .onAppear {
            guard isNewFromCollaborator else { return }
            glowOpacity = 0.22
            withAnimation(.easeOut(duration: 1.0).delay(0.15)) {
                glowOpacity = 0
            }
        }
    }

    // MARK: Subtitle

    @ViewBuilder
    private var subtitleText: some View {
        if let assignee, !item.isChecked {
            HStack(spacing: 4) {
                PersonAvatar(person: assignee, size: 14)
                Text(assignee.isMe ? "Yours" : assignee.name)
                    .lineLimit(1)
            }
            .font(.system(size: 12, weight: assignee.isMe ? .semibold : .regular))
            .foregroundStyle(assignee.isMe ? accentColor : .secondary)
        } else if !item.isChecked, let recipe = item.recipeSource {
            // Recipe-imported item
            HStack(spacing: 3) {
                Image(systemName: "fork.knife")
                    .font(.system(size: 10, weight: .medium))
                Text(recipe)
                    .font(.system(size: 12))
                    .lineLimit(1)
            }
            .foregroundStyle(.secondary)
        } else if item.isChecked, let checkedBy = item.checkedBy {
            // Collaborator-checked item
            HStack(spacing: 3) {
                Text("✅")
                    .font(.system(size: 10))
                Text("by \(checkedBy)")
                    .font(.system(size: 12))
                    .foregroundStyle(.tertiary)
            }
        } else {
            // Default: category name
            Text(item.category.displayName)
                .font(.system(size: 13))
                .foregroundStyle(.tertiary)
        }
    }

    // MARK: Due, note, or when it was added

    /// When it's due and its note (for everyone to see), else who added it when.
    @ViewBuilder
    private var detailLine: some View {
        let note = item.notes?.trimmingCharacters(in: .whitespacesAndNewlines)
        if item.dueDate == nil && (note ?? "").isEmpty {
            timestampText
        } else {
            HStack(spacing: 4) {
                if let due = item.dueDate {
                    Label(DueText.text(due), systemImage: "clock")
                        .foregroundStyle(due < .now ? Color.red : .secondary)
                }
                if let note, !note.isEmpty {
                    Text((item.dueDate == nil ? "" : "· ") + "💬 " + note)
                        .foregroundStyle(.secondary)
                }
            }
            .font(.system(size: 12))
            .lineLimit(1)
        }
    }

    // MARK: Timestamp

    private var timestampText: some View {
        Text(ItemAttribution.addedText(relative: item.createdAt.relativeFormatted, addedBy: item.addedBy, isShared: isShared))
            .font(.system(size: 12))
            .foregroundStyle(.tertiary)
            .lineLimit(1)
    }
}

extension ItemRow where AssignControl == EmptyView {
    init(item: ListItem, accentColor: Color, isShared: Bool = false, isNewFromCollaborator: Bool = false,
         onToggle: @escaping () -> Void) {
        self.init(item: item, accentColor: accentColor, isShared: isShared,
                  isNewFromCollaborator: isNewFromCollaborator, assignControl: { EmptyView() }, onToggle: onToggle)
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

struct CheckboxButton: View {
    /// What VoiceOver announces the checkbox as: "Milk, Not collected, Button".
    let itemName: String
    let isChecked: Bool
    let color: Color
    let onToggle: () -> Void

    @State private var bouncing      = false
    @State private var showConfetti  = false

    var body: some View {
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
                Circle()
                    .stroke(
                        isChecked ? color : Color.systemGray4,
                        lineWidth: 2
                    )
                    .frame(width: 26, height: 26)

                if isChecked {
                    Circle()
                        .fill(color)
                        .frame(width: 26, height: 26)
                        .transition(.scale.combined(with: .opacity))

                    Image(systemName: "checkmark")
                        .font(.system(size: 12, weight: .bold))
                        .foregroundStyle(.white)
                        .transition(.scale.combined(with: .opacity))
                }

                if showConfetti {
                    ConfettiView(color: color)
                }
            }
            .scaleEffect(bouncing ? 1.25 : 1.0)
            .animation(.spring(response: 0.28, dampingFraction: 0.45), value: bouncing)
            .animation(.spring(response: 0.3, dampingFraction: 0.6), value: isChecked)
            .onChange(of: bouncing) {
                if bouncing {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.14) {
                        bouncing = false
                    }
                }
            }
        }
        .buttonStyle(.plain)
        .frame(width: 44, height: 44)
        .contentShape(Rectangle())
        .accessibilityLabel(itemName)
        .accessibilityValue(isChecked ? "Collected" : "Not collected")
        .accessibilityHint(isChecked ? "Double-tap to mark not collected" : "Double-tap to mark collected")
    }
}

// MARK: - Confetti View

private struct ConfettiView: View {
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
            accentColor: .green,
            onToggle: {}
        )
        ItemRow(
            item: ListItem(name: "Cheddar Cheese", emoji: "🧀", quantity: 2, unit: "each",
                           category: .dairy, isChecked: true),
            accentColor: .blue,
            onToggle: {}
        )
        ItemRow(
            item: ListItem(name: "Orange Juice", emoji: "🧃", quantity: 1.5, unit: "L",
                           category: .beverages),
            accentColor: .orange,
            onToggle: {}
        )
    }
    .padding()
    .background(Color.secondarySystemBackground)
}
