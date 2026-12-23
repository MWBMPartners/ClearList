//
//  ViewsItemNotesField.swift
//  Clearlist
//
//  The notes in an item's details. The field grows with its text, and the page scrolls just far enough to keep the end in
//  view while the caret is there.
//
//  Identifier: `item-notes`.
//

import SwiftUI

struct ItemNotesField: View {
    /// The stored notes.
    let notes: String
    /// The page the field is on.
    let page: ScrollViewProxy
    /// The room the keyboard and its Done bar take. They arrive after focus, so the page scrolls again when it changes.
    let keyboardInset: CGFloat
    let save: (String) -> Void

    @State private var draft = TypingDraft()
    @State private var selection: TextSelection?
    @FocusState private var focused: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private static let endID = "item-notes-field"

    private var shown: String { draft.text ?? notes }

    var body: some View {
        TextField("Add a note…", text: Binding(get: { shown }, set: { draft.type($0, save: save) }),
                  selection: $selection, axis: .vertical)
            .lineLimit(3...)
            .focused($focused)
            .accessibilityIdentifier("item-notes")
            .appFont(size: 15)
            .padding(16)
            .background(Theme.current.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            // A marker over the field's last line; scrolling to it keeps the end of the text visible.
            .overlay(alignment: .bottom) {
                Color.clear.frame(height: 48).id(Self.endID).allowsHitTesting(false)
            }
            .onChange(of: focused) {
                if focused { followCaret() } else { draft.finish() }
            }
            .onChange(of: shown) { followCaret() }
            .onChange(of: selection) { followCaret() }
            .onChange(of: keyboardInset) { followCaret() }
            .onDisappear { draft.finish() }
    }

    /// True when the caret sits at the end of the text, where the keyboard would cover it.
    private var caretAtEnd: Bool {
        guard let selection, case .selection(let range) = selection.indices else { return false }
        return range.isEmpty && range.upperBound == shown.endIndex
    }

    /// Scrolls just far enough to show the field's end, only while the caret is there. Edits elsewhere in the text are left
    /// to the system's own caret-follow.
    private func followCaret() {
        guard focused, caretAtEnd else { return }
        if reduceMotion {
            page.scrollTo(Self.endID, anchor: nil)
        } else {
            withAnimation(.easeOut(duration: 0.15)) { page.scrollTo(Self.endID, anchor: nil) }
        }
    }
}
