//
//  ViewsShakeSuggestSheet.swift
//  Clearlist
//
//  Shake detection + "Forgotten something?" suggestion sheet.
//  Flow: device shake → rate-limit check → build suggestions → show chip grid sheet.
//

import SwiftUI
import Combine

// MARK: - Shake Suggestion Model

struct ShakeSuggestion: Identifiable {
    let id       = UUID()
    let name:      String
    let emoji:     String
    let category:  AisleCategory
    var isAdded:   Bool = false

    /// Fallback list shown when no purchase history is available.
    static let commonlyForgotten: [ShakeSuggestion] = [
        .init(name: "Butter",       emoji: "🧈", category: .dairy),
        .init(name: "Salt",         emoji: "🧂", category: .spicesCondiments),
        .init(name: "Toilet Paper", emoji: "🧻", category: .household),
        .init(name: "Sponges",      emoji: "🧽", category: .cleaning),
        .init(name: "Bin Bags",     emoji: "🗑️", category: .household),
        .init(name: "Olive Oil",    emoji: "🫒", category: .cannedPantry),
        .init(name: "Garlic",       emoji: "🧄", category: .produce),
        .init(name: "Onions",       emoji: "🧅", category: .produce),
        .init(name: "Eggs",         emoji: "🥚", category: .dairy),
        .init(name: "Milk",         emoji: "🥛", category: .dairy),
    ]
}

// MARK: - Shake Suggest Sheet

struct ShakeSuggestSheet: View {
    let accentColor: Color
    @Binding var items: [ShakeSuggestion]
    let isPersonalized: Bool
    let onAdd: (ShakeSuggestion) -> Void
    let onDismiss: () -> Void

    private let engagement = EngagementTracker.shared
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
                    .font(.system(size: 20, weight: .bold))
                Text(isPersonalized
                     ? "Based on your past purchases"
                     : "Common items people forget")
                    .font(.system(size: 14))
                    .foregroundStyle(.secondary)
            }
            .padding(.top, 16)
            .padding(.bottom, 20)

            // ── Chip grid ─────────────────────────────────────────────────
            LazyVGrid(columns: columns, spacing: 12) {
                ForEach(items.indices, id: \.self) { idx in
                    ShakeChip(item: items[idx], accentColor: accentColor) {
                        guard !items[idx].isAdded else { return }
                        withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) {
                            items[idx].isAdded = true
                        }
                        engagement.record(.interacted, for: .shakeSuggest)
                        onAdd(items[idx])
                    }
                }
            }
            .padding(.horizontal, 20)

            Spacer(minLength: 20)

            // ── Dismiss / Done button ─────────────────────────────────────
            let addedCount = items.filter(\.isAdded).count
            Button {
                if addedCount == 0 {
                    engagement.record(.dismissed, for: .shakeSuggest)
                }
                onDismiss()
            } label: {
                Text(addedCount == 0 ? "Dismiss" : "Done · \(addedCount) added")
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(addedCount == 0 ? Color.secondary : .white)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(
                        addedCount == 0 ? Color.secondarySystemBackground : accentColor,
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

    var body: some View {
        Button(action: onAdd) {
            HStack(spacing: 8) {
                Group {
                    if item.isAdded {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 18))
                            .foregroundStyle(.white)
                            .transition(.scale.combined(with: .opacity))
                    } else {
                        Text(item.emoji)
                            .font(.system(size: 18))
                            .transition(.scale.combined(with: .opacity))
                    }
                }
                .frame(width: 22)

                Text(item.name)
                    .font(.system(size: 15, weight: item.isAdded ? .semibold : .regular))
                    .foregroundStyle(item.isAdded ? .white : .primary)
                    .lineLimit(1)

                Spacer(minLength: 0)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
            .background(
                item.isAdded ? accentColor : Color.secondarySystemBackground,
                in: RoundedRectangle(cornerRadius: 12, style: .continuous)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(item.isAdded ? accentColor : Color.systemGray4, lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
        .animation(.spring(response: 0.3, dampingFraction: 0.7), value: item.isAdded)
    }
}

// MARK: - Shake Detection (iOS only)

#if canImport(UIKit)
import UIKit

private final class ShakeableUIView: UIView {
    var onShake: (() -> Void)?

    override var canBecomeFirstResponder: Bool { true }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window != nil { becomeFirstResponder() }
    }

    override func motionEnded(_ motion: UIEvent.EventSubtype, with event: UIEvent?) {
        super.motionEnded(motion, with: event)
        if motion == .motionShake { onShake?() }
    }
}

private struct ShakeDetectorView: UIViewRepresentable {
    let onShake: () -> Void

    func makeUIView(context: Context) -> ShakeableUIView {
        let v = ShakeableUIView()
        v.onShake = onShake
        v.backgroundColor = .clear
        v.isUserInteractionEnabled = false
        return v
    }

    func updateUIView(_ uiView: ShakeableUIView, context: Context) {
        uiView.onShake = onShake
    }
}

extension View {
    /// Calls `action` when the device is shaken. iOS only.
    func onShake(_ action: @escaping () -> Void) -> some View {
        self.background(ShakeDetectorView(onShake: action).frame(width: 0, height: 0))
    }
}
#endif
