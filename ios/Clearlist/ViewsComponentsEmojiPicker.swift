//
//  EmojiPicker.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI

// MARK: - Emoji Picker Sheet

/// An item's emoji: any one from the system emoji keyboard (all of them, with
/// its search), or none. The item sheet remembers the choice for the item's name.
struct EmojiPickerSheet: View {
    @Binding var selectedEmoji: String
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            VStack(spacing: 14) {
                Group {
                    if selectedEmoji.isEmpty {
                        Image(systemName: "face.smiling")
                            .font(.app(size: 40, weight: .light))
                            .foregroundStyle(theme.textTertiary)
                    } else {
                        Text(selectedEmoji).font(.app(size: 60))
                    }
                }
                .frame(width: 96, height: 96)
                .background(theme.field, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
                .accessibilityHidden(true)

                Text("Pick any emoji from the keyboard. Clearlist uses it for this item from now on.")
                    .font(.app(.subheadline))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 32)

                if !selectedEmoji.isEmpty {
                    Button("Remove Emoji", role: .destructive) {
                        selectedEmoji = ""
                        dismiss()
                    }
                    .font(.app(.subheadline, weight: .semibold))
                }

                #if canImport(UIKit)
                EmojiKeyboardField { emoji in
                    selectedEmoji = emoji
                    dismiss()
                }
                .frame(width: 1, height: 1)
                .opacity(0.02)
                #endif

                Spacer(minLength: 0)
            }
            .padding(.top, 12)
            .frame(maxWidth: .infinity)
            .navigationTitle("Emoji")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium])
        .presentationDragIndicator(.visible)
    }
}

// MARK: - Preview

#Preview {
    EmojiPickerSheet(selectedEmoji: .constant("🛒"))
}
