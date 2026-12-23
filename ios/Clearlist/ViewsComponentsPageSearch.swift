//
//  ViewsComponentsPageSearch.swift
//  Clearlist
//
//  The search field of a page that is pushed, searched and closed by its own choice: a place, a currency, a time zone.
//
//  Not `.searchable`: that puts the navigation bar into a search of its own, and a page closed while it is active, or
//  while it is ending, can leave the search bar over the page underneath or not close at all. A field on the page has
//  no such state, so a choice always closes it.
//

import SwiftUI

extension View {
    /// A search field that stays at the top of a List. `focus` lets the page put the keyboard up itself.
    func pageSearch(text: Binding<String>, prompt: String, focus: FocusState<Bool>.Binding? = nil) -> some View {
        modifier(PageSearch(text: text, prompt: prompt, focus: focus))
    }
}

private struct PageSearch: ViewModifier {
    @Binding var text: String
    let prompt: String
    let focus: FocusState<Bool>.Binding?

    @FocusState private var own: Bool

    func body(content: Content) -> some View {
        content
            .scrollDismissesKeyboard(.immediately)
            .safeAreaInset(edge: .top, spacing: 0) {
                field
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .background(Theme.current.canvas)
            }
    }

    private var field: some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.fieldRadius, style: .continuous)
        return HStack(spacing: 8) {
            Image(systemName: "magnifyingglass")
                .appFont(size: 15)
                .foregroundStyle(theme.textSecondary)
                .accessibilityHidden(true)
            TextField(prompt, text: $text)
                .appFont(size: 17)
                .focused(focus ?? $own)
                .submitLabel(.search)
                .autocorrectionDisabled()
                .frame(minHeight: 44)
                .accessibilityLabel(prompt)
                .accessibilityAddTraits(.isSearchField)
                .accessibilityIdentifier("page-search")
            if !text.isEmpty {
                Button {
                    text = ""
                    (focus ?? $own).wrappedValue = true
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .appFont(size: 15)
                        .foregroundStyle(theme.textSecondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Clear text")
            }
        }
        .padding(.leading, 12)
        // The clear button's tap area reaches the field's edge.
        .padding(.trailing, text.isEmpty ? 12 : 0)
        // As its rows: Tint's canvas is white, so the field takes the grey.
        .background(theme.style == .tint ? theme.field : theme.surface, in: shape)
        .overlay { if theme.style != .native { shape.strokeBorder(theme.separator, lineWidth: 1) } }
    }
}
