//
//  ViewsShakeSuggestSheet.swift
//  Clearlist
//
//  "Forgotten something?" suggestion sheet, shown when the device is shaken
//  (detection: `onShake` in UtilitiesExtensions.swift).
//

import SwiftUI

// MARK: - Shake Suggestion Model

struct ShakeSuggestion: Identifiable {
    let id       = UUID()
    let name:      String
    let emoji:     String
    let category:  AisleCategory
    var isAdded:   Bool = false

    /// Fallback list shown when no purchase history is available.
    static let commonlyForgotten: [ShakeSuggestion] = [
        "Butter", "Salt", "Toilet Paper", "Sponges", "Bin Bags", "Olive Oil", "Garlic", "Onions", "Eggs", "Milk",
    ].map { name in
        let match = EmojiMatchingService.exactMatch(for: name)
        return ShakeSuggestion(name: name, emoji: match?.emoji ?? "📦", category: match?.category ?? .other)
    }

    /// Marks the suggestion with `id` as added; returns it, or nil when it's
    /// gone (the sheet cleared its items) or was already added.
    static func markAdded(_ id: UUID, in items: inout [ShakeSuggestion]) -> ShakeSuggestion? {
        guard let index = items.firstIndex(where: { $0.id == id }), !items[index].isAdded else { return nil }
        items[index].isAdded = true
        return items[index]
    }
}

// MARK: - Shake Suggest Sheet

struct ShakeSuggestSheet: View {
    let accentColor: Color
    @Binding var items: [ShakeSuggestion]
    let isPersonalized: Bool
    let onAdd: (ShakeSuggestion) -> Void
    let onDismiss: () -> Void

    @Environment(\.self) private var environment

    private let columns = [GridItem(.flexible()), GridItem(.flexible())]

    var body: some View {
        VStack(spacing: 0) {

            // ── Drag handle ───────────────────────────────────────────────
            Capsule()
                .fill(Color.systemGray4)
                .frame(width: 36, height: 4)
                .padding(.top, 12)

            // ── Header ────────────────────────────────────────────────────
            VStack(spacing: 4) {
                Text("Forgotten something? 🤔")
                    .appFont(size: 20, weight: .bold)
                Text(isPersonalized
                     ? "Based on your past purchases"
                     : "Common items people forget")
                    .appFont(size: 14)
                    .foregroundStyle(.secondary)
            }
            .padding(.top, 16)
            .padding(.bottom, 20)

            // ── Chip grid ─────────────────────────────────────────────────
            // Chips go by id, not index: the list empties as the sheet closes, and a
            // lazily built cell holding an old index would read past its end.
            LazyVGrid(columns: columns, spacing: 12) {
                ForEach(items) { item in
                    ShakeChip(item: item, accentColor: accentColor) {
                        var added: ShakeSuggestion?
                        withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) {
                            added = ShakeSuggestion.markAdded(item.id, in: &items)
                        }
                        if let added { onAdd(added) }
                    }
                }
            }
            .padding(.horizontal, 20)

            Spacer(minLength: 20)

            // ── Dismiss / Done button ─────────────────────────────────────
            let addedCount = items.filter(\.isAdded).count
            Button(action: onDismiss) {
                Text(addedCount == 0 ? "Dismiss" : "Done · \(addedCount) added")
                    .appFont(size: 16, weight: .semibold)
                    // On the list's colour, white or black, whichever reads (white on a light list colour was 2.4:1).
                    .foregroundStyle(addedCount == 0 ? Theme.current.textSecondary : accentColor.textOnFill(in: environment))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(
                        addedCount == 0 ? Theme.current.field : accentColor,
                        in: RoundedRectangle(cornerRadius: 14, style: .continuous)
                    )
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 20)
            .padding(.bottom, 32)
        }
    }
}

// MARK: - Chip

private struct ShakeChip: View {
    let item: ShakeSuggestion
    let accentColor: Color
    let onAdd: () -> Void

    @Environment(\.self) private var environment

    var body: some View {
        Button(action: onAdd) {
            HStack(spacing: 8) {
                Group {
                    if item.isAdded {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.app(size: 18))
                            .foregroundStyle(accentColor.textOnFill(in: environment))
                            .transition(.scale.combined(with: .opacity))
                    } else {
                        Image(systemName: "plus.circle")
                            .font(.app(size: 18))
                            .foregroundStyle(.secondary)
                            .transition(.scale.combined(with: .opacity))
                    }
                }
                .frame(width: 22)

                Text(item.name)
                    .appFont(size: 15, weight: item.isAdded ? .semibold : .regular)
                    .foregroundStyle(item.isAdded ? accentColor.textOnFill(in: environment) : .primary)
                    .lineLimit(2)

                Spacer(minLength: 0)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
            .background(
                item.isAdded ? accentColor : Theme.current.field,
                in: RoundedRectangle(cornerRadius: 12, style: .continuous)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(item.isAdded ? accentColor : Color.systemGray4, lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(item.isAdded ? .isSelected : [])
        .animation(.spring(response: 0.3, dampingFraction: 0.7), value: item.isAdded)
    }
}
