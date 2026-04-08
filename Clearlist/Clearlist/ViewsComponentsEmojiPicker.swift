//
//  EmojiPicker.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import Combine

// MARK: - Data Model

struct EmojiCategory: Identifiable {
    let id = UUID()
    let name: String
    let emojis: [String]
}

// MARK: - Emoji Picker Sheet

struct EmojiPickerSheet: View {
    @Binding var selectedEmoji: String
    @Environment(\.dismiss) private var dismiss

    private let columns = Array(repeating: GridItem(.flexible(), spacing: 2), count: 7)

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 20, pinnedViews: .sectionHeaders) {
                    ForEach(EmojiPickerSheet.categories) { category in
                        Section {
                            LazyVGrid(columns: columns, spacing: 2) {
                                ForEach(category.emojis, id: \.self) { emoji in
                                    emojiButton(emoji)
                                }
                            }
                        } header: {
                            Text(category.name)
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(.secondary)
                                .textCase(.uppercase)
                                .tracking(0.5)
                                .padding(.horizontal, 16)
                                .padding(.vertical, 6)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .background(.regularMaterial)
                        }
                    }
                }
                .padding(.bottom, 16)
            }
            .scrollIndicators(.hidden)
            .navigationTitle("Choose Emoji")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    @ViewBuilder
    private func emojiButton(_ emoji: String) -> some View {
        let isSelected = selectedEmoji == emoji
        Button {
            selectedEmoji = emoji
            dismiss()
        } label: {
            Text(emoji)
                .font(.system(size: 30))
                .frame(maxWidth: .infinity)
                .aspectRatio(1, contentMode: .fit)
                .background(
                    isSelected
                        ? Color.accentColor.opacity(0.15)
                        : Color.clear,
                    in: RoundedRectangle(cornerRadius: 8, style: .continuous)
                )
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Emoji Data

extension EmojiPickerSheet {
    static let categories: [EmojiCategory] = [
        .init(name: "Lists & Tasks", emojis: [
            "📋", "✅", "📝", "📌", "🎯", "💡", "🗒️", "📁",
            "🗂️", "⭐", "🔖", "📎", "🏆", "💰", "🌟", "🔔",
            "🗓️", "📅", "⏰", "🧭",
        ]),
        .init(name: "Grocery & Food", emojis: [
            "🛒", "🥦", "🍎", "🥕", "🍞", "🥛", "🧃", "🍗",
            "🧀", "🥚", "🍝", "🍕", "🧄", "🫐", "🍊", "🥑",
            "🥩", "🫒", "🥗", "🍅", "🧅", "🌽", "🍇", "🍋",
        ]),
        .init(name: "Home & Supplies", emojis: [
            "🏠", "🧹", "🧴", "🪣", "🔧", "🛠️", "🪴", "🧼",
            "🪥", "🫙", "🪑", "🪞", "🛏️", "🚿", "💊", "🧺",
            "🪟", "🚪", "🔑", "🧯",
        ]),
        .init(name: "Travel & Packing", emojis: [
            "🧳", "✈️", "🗺️", "🏖️", "🏔️", "🎒", "📷", "🌍",
            "🏨", "🚢", "🚗", "🏕️", "🌴", "🎫", "🛂", "🧭",
            "🏄", "🚂", "🛵", "⛵",
        ]),
        .init(name: "Gifts & Events", emojis: [
            "🎁", "🎉", "🎊", "🎄", "🎃", "🎓", "🎂", "🥂",
            "💝", "🎀", "🎈", "🪄", "🎆", "✨", "🪅", "🎗️",
            "🎟️", "🏅", "🥇", "💌",
        ]),
        .init(name: "Work & Lifestyle", emojis: [
            "💼", "📚", "🎮", "🏋️", "🧘", "🎵", "🎬", "🖥️",
            "📱", "🌿", "🏃", "🎨", "🧪", "🔬", "✏️", "📐",
            "🎙️", "🎧", "📡", "🧬",
        ]),
    ]
}

// MARK: - Preview

#Preview {
    EmojiPickerSheet(selectedEmoji: .constant("🛒"))
}
