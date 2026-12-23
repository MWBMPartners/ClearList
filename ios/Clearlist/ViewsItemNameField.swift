//
//  ViewsItemNameField.swift
//  Clearlist
//
//  The name in an item's details, with its pencil. It keeps what is being typed to itself and saves it when the typing
//  pauses, or when the field or the sheet is left. Saved on every key, each letter drew the sheet, the list and the Lists
//  screen behind them again, and a letter typed while the phone was busy with that could be lost.
//
//  Identifiers: `item-name-field`, `item-name-edit`.
//

import SwiftUI

struct ItemNameField: View {
    /// The stored name.
    let name: String
    let accentColor: Color
    let isReadOnly: Bool
    /// Goes up to start renaming, as the pencil does.
    let renames: Int
    let save: (String) -> Void

    /// What the field holds from its first change until it is left.
    @State private var typed: String?
    /// Waits for the typing to pause; set while `typed` isn't saved.
    @State private var saving: Task<Void, Never>?
    @State private var selection: TextSelection?
    @FocusState private var focused: Bool

    private var shown: String { typed ?? name }

    /// The field wraps long names (vertical axis), where Return would insert a newline. Return ends editing instead and no
    /// newline is ever stored, however it arrives (typed, pasted).
    private var text: Binding<String> {
        Binding(get: { shown }, set: { value in
            let ends = value.contains(where: \.isNewline)
            typed = ends ? value.split(whereSeparator: \.isNewline).joined(separator: " ") : value
            saving?.cancel()
            saving = Task {
                try? await Task.sleep(for: .milliseconds(300))
                if !Task.isCancelled { saveTyped() }
            }
            if ends { focused = false }
        })
    }

    var body: some View {
        HStack(spacing: 4) {
            // A hidden copy of the name sizes the field to its text, so the pencil sits right
            // after the name and the pair stays centred; a long name fills the row (the
            // pencil keeps its own room) and the field scrolls as before.
            Text(shown.isEmpty ? "Item name" : shown)
                .appFont(size: 24, weight: .bold)
                .lineLimit(1...3)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 4)
                .hidden()
                .accessibilityHidden(true)
                .overlay {
                    TextField("Item name", text: text, selection: $selection, axis: .vertical)
                        .lineLimit(1...3)
                        .appFont(size: 24, weight: .bold)
                        .multilineTextAlignment(.center)
                        .submitLabel(.done)
                        .focused($focused)
                        .accessibilityIdentifier("item-name-field")
                }
            if !isReadOnly {
                Button(action: beginRenaming) {
                    Image(systemName: "pencil")
                        .font(.app(size: 16, weight: .semibold))
                        .foregroundStyle(accentColor)
                        .frame(width: 32, height: 32)
                        // 6 pt all round makes the tap target 44 × 44 (the HIG minimum) without a bigger glyph.
                        .padding(6)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Rename")
                .accessibilityIdentifier("item-name-edit")
            }
        }
        .onChange(of: renames) { beginRenaming() }
        .onChange(of: focused) {
            guard !focused else { return }
            saveTyped()
            typed = nil
        }
        .onDisappear {
            // The sheet puts an emptied name back as it closes; nothing empty is saved after that.
            if !shown.allSatisfy(\.isWhitespace) { saveTyped() }
            saving?.cancel()
        }
    }

    private func saveTyped() {
        guard saving != nil, let typed else { return }
        saving = nil
        save(typed)
    }

    /// Focuses the name and selects all of it, so typing replaces it. The selection is set
    /// once the field has focus (set earlier it is dropped).
    private func beginRenaming() {
        guard !isReadOnly else { return }
        focused = true
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(150))
            guard focused, !isReadOnly else { return }
            selection = TextSelection(range: shown.startIndex..<shown.endIndex)
        }
    }
}
