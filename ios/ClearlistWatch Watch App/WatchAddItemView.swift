//
//  WatchAddItemView.swift
//  ClearlistWatch
//
//  "Add Item" (docs/widgets/DESIGN.md §8.1, S53): `TextFieldLink` offers dictation, Scribble and the keyboard. What is
//  said goes through the same name splitting as everywhere else, and each name is queued for the phone as an `add`.
//

import SwiftUI

struct WatchAddItemView: View {
    let listID: String
    @EnvironmentObject var connectivity: WatchConnectivityManager
    @State private var added = 0

    var body: some View {
        TextFieldLink(prompt: Text(WatchCopy.addItem)) {
            Image(systemName: "plus")
        } onSubmit: { text in
            added += connectivity.add(listID: listID, text: text)
        }
        .accessibilityLabel(WatchCopy.addItem)
        .accessibilityIdentifier("watch-add-item")
        .sensoryFeedback(.success, trigger: added)
    }
}
